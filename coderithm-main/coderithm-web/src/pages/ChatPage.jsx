import { useEffect, useRef, useState } from 'react';
import { useParams, useSearchParams } from 'react-router-dom';
import {
  AlertCircle,
  Bot,
  Bug,
  FileCode2,
  Loader2,
  Send,
  Sparkles,
  User,
  Wrench,
} from 'lucide-react';
import { agentApi, ragApi, repoApi } from '../api/endpoints';
import { formatApiError } from '../api/client';
import { streamRagChat } from '../api/sseChat';
import ActionConfirmationCard from '../components/ActionConfirmationCard';
import CodeSnippetPreview from '../components/CodeSnippetPreview';
import DeveloperDebugPanel from '../components/DeveloperDebugPanel';
import MarkdownRenderer from '../components/MarkdownRenderer';

export default function ChatPage() {
  const { id: routeRepoId } = useParams();
  const [searchParams] = useSearchParams();
  const initialConversationId = searchParams.get('conversationId');

  const [repos, setRepos] = useState([]);
  const [selectedRepoId, setSelectedRepoId] = useState(routeRepoId || '');
  const [conversationId, setConversationId] = useState(initialConversationId || null);
  const [mode, setMode] = useState('sse'); // 'sse' | 'agent_auto' | 'agent_action' | 'agent_both'
  const [language, setLanguage] = useState('');
  const [filePathPrefix, setFilePathPrefix] = useState('');
  const [prompt, setPrompt] = useState('');
  const [messages, setMessages] = useState([]);
  const [pendingActions, setPendingActions] = useState([]);
  const [sending, setSending] = useState(false);
  const [busyActionId, setBusyActionId] = useState(null);
  const [error, setError] = useState('');

  const [showDebug, setShowDebug] = useState(true);
  const [debugState, setDebugState] = useState({ retrievedChunks: [], metrics: null, clientLatencyMs: null });
  const [previewSnippet, setPreviewSnippet] = useState(null);
  const [snippetLoading, setSnippetLoading] = useState(false);
  const [snippetError, setSnippetError] = useState('');

  const abortRef = useRef(null);

  useEffect(() => {
    repoApi
      .list()
      .then((list) => {
        setRepos(list);
        if (!routeRepoId && list.length > 0 && !selectedRepoId) {
          const ready = list.find((r) => r.status === 'READY') || list[0];
          setSelectedRepoId(ready.id);
        }
      })
      .catch((err) => setError(formatApiError(err, 'Failed to load repositories')));
  }, [routeRepoId, selectedRepoId]);

  useEffect(() => {
    if (routeRepoId) {
      setSelectedRepoId(routeRepoId);
    }
  }, [routeRepoId]);

  useEffect(() => {
    if (!selectedRepoId) {
      return;
    }
    agentApi
      .listActions(selectedRepoId)
      .then((actions) => setPendingActions(actions))
      .catch(() => setPendingActions([]));

    if (initialConversationId) {
      ragApi
        .getConversation(selectedRepoId, initialConversationId)
        .then((detail) => {
          setConversationId(detail.id);
          setMessages(
            detail.messages.map((m) => ({
              id: m.id,
              role: m.role,
              content: m.content,
              citations: m.citations || [],
            }))
          );
        })
        .catch(() => {});
    }
  }, [selectedRepoId, initialConversationId]);

  const handleCitationClick = async (citation) => {
    setSnippetError('');
    const cachedChunk = debugState.retrievedChunks.find((c) => c.chunkId === citation.chunkId);
    if (cachedChunk) {
      setPreviewSnippet(cachedChunk);
      return;
    }
    setSnippetLoading(true);
    setPreviewSnippet(null);
    try {
      const fetched = await ragApi.getChunk(selectedRepoId, citation.chunkId);
      setPreviewSnippet(fetched);
    } catch (err) {
      setSnippetError(formatApiError(err, 'Failed to load code snippet preview'));
    } finally {
      setSnippetLoading(false);
    }
  };

  const handleSubmit = async (e) => {
    e.preventDefault();
    if (!selectedRepoId || !prompt.trim() || sending) {
      return;
    }

    const userQuestion = prompt.trim();
    setPrompt('');
    setError('');
    setSending(true);
    const clientStart = performance.now();

    const userMsgId = `user-${Date.now()}`;
    const assistantMsgId = `assistant-${Date.now() + 1}`;
    setMessages((prev) => [...prev, { id: userMsgId, role: 'USER', content: userQuestion, citations: [] }]);

    if (mode === 'sse') {
      setMessages((prev) => [
        ...prev,
        { id: assistantMsgId, role: 'ASSISTANT', content: '', citations: [], streaming: true },
      ]);

      const controller = new AbortController();
      abortRef.current = controller;

      try {
        await streamRagChat({
          payload: {
            repoId: selectedRepoId,
            question: userQuestion,
            conversationId,
            language: language.trim() || null,
            filePathPrefix: filePathPrefix.trim() || null,
          },
          signal: controller.signal,
          onToken: (delta) => {
            setMessages((prev) =>
              prev.map((m) => (m.id === assistantMsgId ? { ...m, content: m.content + delta } : m))
            );
          },
          onCitations: (payload) => {
            if (payload?.conversationId) {
              setConversationId(payload.conversationId);
            }
            setMessages((prev) =>
              prev.map((m) =>
                m.id === assistantMsgId ? { ...m, citations: payload?.citations || [] } : m
              )
            );
            setDebugState((prev) => ({
              ...prev,
              retrievedChunks: payload?.retrievedChunks || [],
            }));
          },
          onDone: (done) => {
            const clientLatencyMs = Math.round(performance.now() - clientStart);
            if (done?.conversationId) {
              setConversationId(done.conversationId);
            }
            setMessages((prev) =>
              prev.map((m) => (m.id === assistantMsgId ? { ...m, streaming: false } : m))
            );
            setDebugState((prev) => ({
              ...prev,
              clientLatencyMs,
              metrics: {
                retrievalStrategy: done?.retrievalStrategy || 'HYBRID_RRF',
                cacheHit: Boolean(done?.cached),
                latencyMs: done?.latencyMs ?? clientLatencyMs,
                promptTokens: done?.promptTokens ?? 0,
                completionTokens: done?.completionTokens ?? 0,
                totalTokens: done?.totalTokens ?? 0,
              },
            }));
          },
          onError: (msg) => {
            setError(msg);
            setMessages((prev) =>
              prev.map((m) =>
                m.id === assistantMsgId
                  ? { ...m, streaming: false, content: m.content || `Error: ${msg}` }
                  : m
              )
            );
          },
        });
      } catch (err) {
        const msg = err?.name === 'AbortError' ? 'Stream cancelled' : formatApiError(err, 'Streaming failed');
        setError(msg);
        setMessages((prev) =>
          prev.map((m) =>
            m.id === assistantMsgId ? { ...m, streaming: false, content: m.content || msg } : m
          )
        );
      } finally {
        setSending(false);
        abortRef.current = null;
      }
      return;
    }

    // Agent / MCP Tool mode (QUESTION / ACTION / BOTH)
    const routeHint =
      mode === 'agent_action' ? 'ACTION' : mode === 'agent_both' ? 'BOTH' : null;
    try {
      const resp = await agentApi.run({
        repoId: selectedRepoId,
        question: userQuestion,
        conversationId,
        routeHint,
        language: language.trim() || null,
        filePathPrefix: filePathPrefix.trim() || null,
      });
      const clientLatencyMs = Math.round(performance.now() - clientStart);
      if (resp.conversationId) {
        setConversationId(resp.conversationId);
      }
      setMessages((prev) => [
        ...prev,
        {
          id: assistantMsgId,
          role: 'ASSISTANT',
          content: resp.answer,
          citations: resp.citations || [],
          route: resp.route,
          toolExecutions: resp.toolExecutions || [],
          pendingActions: resp.pendingActions || [],
        },
      ]);

      if (resp.pendingActions?.length > 0) {
        setPendingActions((prev) => {
          const existingIds = new Set(prev.map((a) => a.id));
          const fresh = resp.pendingActions.filter((a) => !existingIds.has(a.id));
          return [...fresh, ...prev];
        });
      }

      setDebugState({
        retrievedChunks: resp.retrievedChunks || [],
        metrics: resp.metrics || {
          retrievalStrategy: resp.route,
          cacheHit: false,
          latencyMs: clientLatencyMs,
          promptTokens: 0,
          completionTokens: 0,
          totalTokens: 0,
        },
        clientLatencyMs,
      });
    } catch (err) {
      setError(formatApiError(err, 'Agent request failed'));
    } finally {
      setSending(false);
    }
  };

  const syncUpdatedAction = (updated) => {
    setPendingActions((prev) => prev.map((a) => (a.id === updated.id ? updated : a)));
    setMessages((prev) =>
      prev.map((m) =>
        m.pendingActions
          ? {
              ...m,
              pendingActions: m.pendingActions.map((a) => (a.id === updated.id ? updated : a)),
            }
          : m
      )
    );
  };

  const handleConfirmAction = async (actionId) => {
    setBusyActionId(actionId);
    setError('');
    try {
      const updated = await agentApi.confirmAction(actionId);
      syncUpdatedAction(updated);
    } catch (err) {
      setError(formatApiError(err, 'Failed to confirm MCP write action'));
    } finally {
      setBusyActionId(null);
    }
  };

  const handleRejectAction = async (actionId, reason) => {
    setBusyActionId(actionId);
    setError('');
    try {
      const updated = await agentApi.rejectAction(actionId, reason);
      syncUpdatedAction(updated);
    } catch (err) {
      setError(formatApiError(err, 'Failed to reject MCP write action'));
    } finally {
      setBusyActionId(null);
    }
  };

  return (
    <div className="space-y-4">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <div>
          <h1 className="text-2xl font-bold text-white flex items-center gap-2">
            <Sparkles className="h-5 w-5 text-cyan-400" />
            AI Engineering Workspace
          </h1>
          <p className="text-xs text-slate-400">
            Streaming RAG with verifiable citations, MCP tool orchestration, and Human-in-the-Loop approvals.
          </p>
        </div>

        <button
          type="button"
          onClick={() => setShowDebug((v) => !v)}
          className={`inline-flex items-center gap-1.5 px-3 py-1.5 rounded-lg text-xs font-semibold border transition-colors ${
            showDebug
              ? 'bg-cyan-500/15 text-cyan-300 border-cyan-500/30'
              : 'bg-slate-900 text-slate-300 border-slate-700'
          }`}
        >
          <Bug className="h-3.5 w-3.5" />
          {showDebug ? 'Hide Debug Panel' : 'Show Debug Panel'}
        </button>
      </div>

      <div className="rounded-xl border border-slate-800 bg-slate-900/70 p-3.5 grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-4 gap-3">
        <label className="space-y-1">
          <span className="text-[11px] text-slate-400">Repository</span>
          <select
            value={selectedRepoId}
            onChange={(e) => {
              setSelectedRepoId(e.target.value);
              setConversationId(null);
              setMessages([]);
              setPreviewSnippet(null);
            }}
            className="w-full rounded-lg bg-slate-950 border border-slate-800 px-3 py-2 text-xs text-white focus:outline-none focus:border-cyan-500"
          >
            <option value="">Select repository...</option>
            {repos.map((r) => (
              <option key={r.id} value={r.id}>
                {r.name} ({r.status})
              </option>
            ))}
          </select>
        </label>

        <label className="space-y-1">
          <span className="text-[11px] text-slate-400">Execution Mode</span>
          <select
            value={mode}
            onChange={(e) => setMode(e.target.value)}
            className="w-full rounded-lg bg-slate-950 border border-slate-800 px-3 py-2 text-xs text-white focus:outline-none focus:border-cyan-500"
          >
            <option value="sse">Streaming RAG Chat (SSE)</option>
            <option value="agent_auto">MCP Agent (Auto Route)</option>
            <option value="agent_action">MCP Agent (Action Tools)</option>
            <option value="agent_both">MCP Agent (RAG + Tools)</option>
          </select>
        </label>

        <label className="space-y-1">
          <span className="text-[11px] text-slate-400">Language Filter (optional)</span>
          <input
            type="text"
            value={language}
            onChange={(e) => setLanguage(e.target.value)}
            placeholder="java, markdown, yaml..."
            className="w-full rounded-lg bg-slate-950 border border-slate-800 px-3 py-2 text-xs text-white focus:outline-none focus:border-cyan-500"
          />
        </label>

        <label className="space-y-1">
          <span className="text-[11px] text-slate-400">Path Prefix Filter (optional)</span>
          <input
            type="text"
            value={filePathPrefix}
            onChange={(e) => setFilePathPrefix(e.target.value)}
            placeholder="src/main/java/"
            className="w-full rounded-lg bg-slate-950 border border-slate-800 px-3 py-2 text-xs text-white focus:outline-none focus:border-cyan-500"
          />
        </label>
      </div>

      {error && (
        <div className="rounded-xl border border-rose-500/40 bg-rose-500/10 px-4 py-3 text-xs text-rose-200 flex items-center gap-2">
          <AlertCircle className="h-4 w-4 shrink-0 text-rose-400" />
          <span>{error}</span>
        </div>
      )}

      <div className={`grid grid-cols-1 ${showDebug ? 'xl:grid-cols-12' : ''} gap-5 items-start`}>
        <div className={`${showDebug ? 'xl:col-span-8' : ''} space-y-4`}>
          <div className="rounded-xl border border-slate-800 bg-slate-900/50 p-4 min-h-[24rem] max-h-[38rem] overflow-y-auto space-y-4">
            {messages.length === 0 ? (
              <div className="h-72 flex flex-col items-center justify-center text-center space-y-2 text-slate-500">
                <Bot className="h-8 w-8 text-cyan-500/50" />
                <p className="text-sm font-medium text-slate-300">
                  Ask anything about your indexed repository
                </p>
                <p className="text-xs max-w-md">
                  Try SSE streaming questions for grounded citations, or switch to MCP Agent mode to inspect GitHub PRs, run read-only SQL, or propose an issue.
                </p>
              </div>
            ) : (
              messages.map((msg) => (
                <div
                  key={msg.id}
                  className={`rounded-xl p-4 space-y-3 ${
                    msg.role === 'USER'
                      ? 'bg-slate-800/70 border border-slate-700/80 ml-6'
                      : 'bg-slate-950/90 border border-slate-800 mr-4'
                  }`}
                >
                  <div className="flex items-center justify-between text-xs text-slate-400">
                    <span className="flex items-center gap-1.5 font-semibold text-slate-200">
                      {msg.role === 'USER' ? (
                        <>
                          <User className="h-3.5 w-3.5 text-cyan-400" /> You
                        </>
                      ) : (
                        <>
                          <Bot className="h-3.5 w-3.5 text-emerald-400" /> Coderithm
                        </>
                      )}
                    </span>
                    {msg.route && (
                      <span className="font-mono text-[10px] px-2 py-0.5 rounded bg-violet-500/15 text-violet-300 border border-violet-500/30">
                        {msg.route}
                      </span>
                    )}
                  </div>

                  {msg.role === 'USER' ? (
                    <p className="text-sm text-slate-100 whitespace-pre-wrap">{msg.content}</p>
                  ) : (
                    <div className="space-y-3">
                      <MarkdownRenderer content={msg.content || (msg.streaming ? 'Thinking...' : '')} />
                      {msg.streaming && (
                        <span className="inline-flex items-center gap-1.5 text-[11px] text-cyan-400">
                          <Loader2 className="h-3 w-3 animate-spin" /> Streaming tokens...
                        </span>
                      )}

                      {msg.citations?.length > 0 && (
                        <div className="pt-2 border-t border-slate-800/80 flex flex-wrap gap-1.5">
                          {msg.citations.map((cit, idx) => (
                            <button
                              key={`${cit.chunkId}-${idx}`}
                              type="button"
                              onClick={() => handleCitationClick(cit)}
                              className="inline-flex items-center gap-1.5 px-2.5 py-1 rounded-lg bg-cyan-500/10 hover:bg-cyan-500/20 border border-cyan-500/25 text-[11px] font-mono text-cyan-300 transition-colors"
                            >
                              <FileCode2 className="h-3 w-3" />
                              {cit.filePath}:{cit.startLine}-{cit.endLine}
                            </button>
                          ))}
                        </div>
                      )}

                      {msg.toolExecutions?.length > 0 && (
                        <div className="pt-2 border-t border-slate-800/80 space-y-1.5">
                          {msg.toolExecutions.map((tool, idx) => (
                            <div
                              key={idx}
                              className="rounded-lg bg-slate-900 border border-slate-800 px-3 py-2 text-xs flex items-center justify-between gap-2"
                            >
                              <span className="flex items-center gap-1.5 font-mono text-cyan-300">
                                <Wrench className="h-3.5 w-3.5" /> {tool.toolName}
                              </span>
                              <span className="text-[11px] font-mono text-slate-400">
                                {tool.outcome} • {tool.durationMs}ms
                              </span>
                            </div>
                          ))}
                        </div>
                      )}

                      {msg.pendingActions?.map((action) => (
                        <ActionConfirmationCard
                          key={action.id}
                          action={action}
                          onConfirm={handleConfirmAction}
                          onReject={handleRejectAction}
                          busyId={busyActionId}
                        />
                      ))}
                    </div>
                  )}
                </div>
              ))
            )}
          </div>

          <CodeSnippetPreview
            snippet={previewSnippet}
            loading={snippetLoading}
            error={snippetError}
            onClose={() => {
              setPreviewSnippet(null);
              setSnippetError('');
            }}
          />

          <form onSubmit={handleSubmit} className="flex gap-2">
            <input
              type="text"
              value={prompt}
              onChange={(e) => setPrompt(e.target.value)}
              disabled={!selectedRepoId || sending}
              placeholder={
                selectedRepoId
                  ? mode === 'sse'
                    ? 'Ask a codebase question (e.g., How does JwtService validate tokens?)...'
                    : 'Request MCP tool or combined RAG+Action (e.g., Create an issue for missing retry test)...'
                  : 'Select or register a repository first...'
              }
              className="flex-1 rounded-xl bg-slate-900 border border-slate-800 px-4 py-3 text-sm text-white placeholder:text-slate-500 focus:outline-none focus:border-cyan-500 disabled:opacity-50"
            />
            <button
              type="submit"
              disabled={!selectedRepoId || !prompt.trim() || sending}
              className="inline-flex items-center gap-2 px-5 py-3 rounded-xl bg-cyan-500 hover:bg-cyan-400 disabled:opacity-50 text-slate-950 font-semibold text-sm transition-colors"
            >
              {sending ? <Loader2 className="h-4 w-4 animate-spin" /> : <Send className="h-4 w-4" />}
              Send
            </button>
          </form>

          {pendingActions.filter((a) => a.status === 'PENDING').length > 0 && (
            <div className="space-y-3 pt-2">
              <h3 className="text-xs font-semibold uppercase tracking-wider text-amber-400">
                Pending Repository Actions
              </h3>
              {pendingActions
                .filter((a) => a.status === 'PENDING')
                .map((action) => (
                  <ActionConfirmationCard
                    key={action.id}
                    action={action}
                    onConfirm={handleConfirmAction}
                    onReject={handleRejectAction}
                    busyId={busyActionId}
                  />
                ))}
            </div>
          )}
        </div>

        {showDebug && (
          <div className="xl:col-span-4">
            <DeveloperDebugPanel debugState={debugState} onSelectChunk={handleCitationClick} />
          </div>
        )}
      </div>
    </div>
  );
}
