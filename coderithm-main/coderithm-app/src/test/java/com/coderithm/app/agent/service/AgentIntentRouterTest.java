package com.coderithm.app.agent.service;

import com.coderithm.app.agent.domain.AgentRoute;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class AgentIntentRouterTest {

    private final AgentIntentRouter router = new AgentIntentRouter();

    @Test
    void classifiesQuestionsActionsAndHybridRequestsAccurately() {
        assertThat(router.classify("How does JwtAuthenticationFilter validate bearer tokens?", null))
                .isEqualTo(AgentRoute.QUESTION);
        assertThat(router.classify("List open PRs and check repository stats", null))
                .isEqualTo(AgentRoute.ACTION);
        assertThat(router.classify("Run SQL query: SELECT id, name FROM repos", null))
                .isEqualTo(AgentRoute.ACTION);
        assertThat(router.classify("Explain JwtAuthenticationFilter and list open PRs", null))
                .isEqualTo(AgentRoute.BOTH);
        assertThat(router.classify("Inspect BillingAccountEntity in src/main/java and create an issue", null))
                .isEqualTo(AgentRoute.BOTH);
        assertThat(router.classify("Anything", AgentRoute.ACTION))
                .isEqualTo(AgentRoute.ACTION);
    }
}
