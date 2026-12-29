package com.coderithm.app.rag.service;

import com.coderithm.app.agent.service.McpIntegrationException;
import com.coderithm.app.common.exception.BadRequestException;
import com.coderithm.app.common.exception.ForbiddenException;
import com.coderithm.app.observability.CoderithmMetrics;
import com.coderithm.app.rag.config.GroqChatProperties;
import com.coderithm.app.rag.config.RagStreamingProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.retry.NonTransientAiException;
import org.springframework.ai.retry.TransientAiException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.ResourceAccessException;
import reactor.core.publisher.Flux;

import java.net.SocketTimeoutException;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeoutException;

@Service
public class GroqChatService {

    private static final Logger log = LoggerFactory.getLogger(GroqChatService.class);

    private final ChatClient chatClient;
    private final GroqChatProperties properties;
    private final RagStreamingProperties streamingProperties;
    private final BackoffSleeper sleeper;
    private final CoderithmMetrics metrics;

    @Autowired
    public GroqChatService(ChatClient groqChatClient,
            GroqChatProperties properties,
            RagStreamingProperties streamingProperties,
            CoderithmMetrics metrics) {
        this(groqChatClient, properties, streamingProperties, Thread::sleep, metrics);
    }

    GroqChatService(ChatClient chatClient, GroqChatProperties properties, BackoffSleeper sleeper) {
        this(chatClient, properties, new RagStreamingProperties(60_000L), sleeper, new CoderithmMetrics());
    }

    GroqChatService(ChatClient chatClient,
            GroqChatProperties properties,
            RagStreamingProperties streamingProperties,
            BackoffSleeper sleeper) {
        this(chatClient, properties, streamingProperties, sleeper, new CoderithmMetrics());
    }

    GroqChatService(ChatClient chatClient,
            GroqChatProperties properties,
            RagStreamingProperties streamingProperties,
            BackoffSleeper sleeper,
            CoderithmMetrics metrics) {
        this.chatClient = chatClient;
        this.properties = properties;
        this.streamingProperties = streamingProperties;
        this.sleeper = sleeper;
        this.metrics = metrics;
    }

    public Flux<String> stream(String systemPrompt, List<Message> historyMessages, String userPrompt) {
        if (properties.apiKey() == null || properties.apiKey().isBlank()) {
            return Flux.error(new ChatProviderException("GROQ_API_KEY is not configured for chat completion"));
        }
        List<Message> safeHistory = historyMessages == null ? List.of() : historyMessages;
        long promptTokens = estimatePromptTokens(systemPrompt, safeHistory, userPrompt);
        return Flux.defer(() -> {
            long startNanos = System.nanoTime();
            StringBuilder outputAccumulator = new StringBuilder();
            return chatClient.prompt()
                    .system(systemPrompt)
                    .messages(safeHistory)
                    .user(userPrompt)
                    .stream()
                    .content()
                    .timeout(Duration.ofMillis(streamingProperties.timeoutMillis()))
                    .doOnNext(outputAccumulator::append)
                    .doOnComplete(() -> {
                        metrics.recordLlmLatency(System.nanoTime() - startNanos, "stream", true);
                        metrics.recordLlmTokens(promptTokens,
                                CoderithmMetrics.estimateTokens(outputAccumulator.toString()), "stream");
                    })
                    .doOnError(err -> metrics.recordLlmLatency(System.nanoTime() - startNanos, "stream", false))
                    .onErrorMap(this::mapStreamingFailure);
        });
    }

    public String complete(String systemPrompt, List<Message> historyMessages, String userPrompt) {
        return completeWithTools(systemPrompt, historyMessages, userPrompt, List.of());
    }

    public String completeWithTools(String systemPrompt,
            List<Message> historyMessages,
            String userPrompt,
            List<org.springframework.ai.tool.ToolCallback> toolCallbacks) {
        if (properties.apiKey() == null || properties.apiKey().isBlank()) {
            throw new ChatProviderException("GROQ_API_KEY is not configured for chat completion");
        }

        int maxRetries = properties.maxRetries();
        long delayMillis = properties.initialBackoffMillis();
        List<Message> safeHistory = historyMessages == null ? List.of() : historyMessages;
        List<org.springframework.ai.tool.ToolCallback> safeTools = toolCallbacks == null ? List.of() : toolCallbacks;
        String mode = safeTools.isEmpty() ? "chat" : "agent";
        long startNanos = System.nanoTime();

        for (int attempt = 0;; attempt++) {
            try {
                var spec = chatClient.prompt()
                        .system(systemPrompt)
                        .messages(safeHistory)
                        .user(userPrompt);
                if (!safeTools.isEmpty()) {
                    spec = spec.options(OpenAiChatOptions.builder()
                            .model(properties.model())
                            .temperature(properties.temperature())
                            .maxTokens(properties.maxTokens())
                            .toolCallbacks(safeTools)
                            .build());
                }
                ChatResponse response = spec.call().chatResponse();
                String content = (response != null && response.getResult() != null
                        && response.getResult().getOutput() != null)
                                ? response.getResult().getOutput().getText()
                                : null;

                if (content == null || content.isBlank()) {
                    throw new ChatProviderException("Groq chat provider returned an empty response");
                }
                recordCompletionMetrics(startNanos, mode, response, systemPrompt, safeHistory, userPrompt, content);
                return content;
            } catch (ChatProviderException | McpIntegrationException | BadRequestException | ForbiddenException ex) {
                metrics.recordLlmLatency(System.nanoTime() - startNanos, mode, false);
                throw ex;
            } catch (RuntimeException ex) {
                FailureClassification classification = classify(ex);
                if (classification.retryable() && attempt < maxRetries) {
                    sleepBackoff(attempt + 1, delayMillis, classification.reason());
                    delayMillis = nextDelay(delayMillis);
                    continue;
                }
                metrics.recordLlmLatency(System.nanoTime() - startNanos, mode, false);
                if (classification.reason().contains("timeout") || classification.reason().contains("network")) {
                    throw new ChatProviderException("Groq chat request failed due to timeout or network error", ex);
                }
                throw new ChatProviderException(
                        "Groq chat request failed (" + classification.reason() + ")", ex);
            }
        }
    }

    private void recordCompletionMetrics(long startNanos,
            String mode,
            ChatResponse response,
            String systemPrompt,
            List<Message> history,
            String userPrompt,
            String content) {
        metrics.recordLlmLatency(System.nanoTime() - startNanos, mode, true);
        Usage usage = response != null && response.getMetadata() != null ? response.getMetadata().getUsage() : null;
        if (usage != null && usage.getTotalTokens() != null && usage.getTotalTokens() > 0) {
            long promptTokens = usage.getPromptTokens() != null ? usage.getPromptTokens() : 0L;
            long completionTokens = usage.getCompletionTokens() != null ? usage.getCompletionTokens() : 0L;
            metrics.recordLlmTokens(promptTokens, completionTokens, mode);
        } else {
            metrics.recordLlmTokens(
                    estimatePromptTokens(systemPrompt, history, userPrompt),
                    CoderithmMetrics.estimateTokens(content),
                    mode);
        }
    }

    private long estimatePromptTokens(String systemPrompt, List<Message> history, String userPrompt) {
        long total = CoderithmMetrics.estimateTokens(systemPrompt) + CoderithmMetrics.estimateTokens(userPrompt);
        if (history != null) {
            for (Message message : history) {
                total += CoderithmMetrics.estimateTokens(message.getText());
            }
        }
        return total;
    }

    private FailureClassification classify(Throwable throwable) {
        Throwable cursor = throwable;
        while (cursor != null) {
            if (cursor instanceof TransientAiException) {
                return new FailureClassification(true, "transient provider error");
            }
            if (cursor instanceof HttpStatusCodeException statusEx) {
                int status = statusEx.getStatusCode().value();
                boolean retryable = status == 429 || status == 408 || status >= 500;
                return new FailureClassification(retryable, "HTTP " + status);
            }
            if (cursor instanceof ResourceAccessException
                    || cursor instanceof SocketTimeoutException
                    || cursor instanceof TimeoutException) {
                return new FailureClassification(true, "timeout/network error");
            }
            if (cursor instanceof NonTransientAiException nonTransient) {
                String msg = nonTransient.getMessage();
                if (msg != null && (msg.startsWith("429") || msg.startsWith("408"))) {
                    return new FailureClassification(true, "HTTP " + msg.substring(0, 3));
                }
                return new FailureClassification(false, "non-retryable provider error");
            }
            cursor = cursor.getCause();
        }
        return new FailureClassification(false, "unexpected provider error");
    }

    private Throwable mapStreamingFailure(Throwable throwable) {
        if (throwable instanceof ChatProviderException) {
            return throwable;
        }
        FailureClassification classification = classify(throwable);
        if (classification.reason().contains("timeout") || classification.reason().contains("network")) {
            return new ChatProviderException("Groq streaming request timed out or encountered a network error",
                    throwable);
        }
        return new ChatProviderException("Groq streaming request failed (" + classification.reason() + ")", throwable);
    }

    private void sleepBackoff(int retryAttempt, long delayMillis, String reason) {
        log.warn("Groq chat API transient failure ({}); retry {} of {} in {} ms",
                reason, retryAttempt, properties.maxRetries(), delayMillis);
        try {
            sleeper.sleep(delayMillis);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new ChatProviderException("Chat completion interrupted during retry backoff", ex);
        }
    }

    private long nextDelay(long currentDelayMillis) {
        long scaled = Math.round(currentDelayMillis * properties.backoffMultiplier());
        return Math.min(properties.maxBackoffMillis(), Math.max(currentDelayMillis, scaled));
    }

    private record FailureClassification(boolean retryable, String reason) {
    }

    @FunctionalInterface
    public interface BackoffSleeper {
        void sleep(long millis) throws InterruptedException;
    }
}
