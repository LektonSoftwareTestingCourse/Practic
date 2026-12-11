package com.processing.apitests;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.processing.apitests.support.Api;
import com.processing.apitests.support.Checks;
import com.processing.apitests.support.Data;
import io.restassured.response.Response;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.stream.IntStream;

import static com.processing.apitests.support.Api.*;
import static io.restassured.RestAssured.given;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.assertFalse;

/** Requires controlled faults in the isolated Compose test project, prepared manually or by the runner. */
@Tag("fault")
class FaultApiTest {
    @Test
    @Tag("switch-down")
    void unavailableSwitchIsGateway503NotBusinessDecline() {
        // given
        ObjectNode request = Data.authorization(freshPan());
        // when
        Response response = Api.faultPost(GATEWAY, "/api/transactions", request);
        // then — connection timeout is mapped to 503, but NoRouteToHostException can escape as 500.
        // Keep the strict mapped outcome: accepting arbitrary 5xx would conceal this known instability.
        response.then().log().ifValidationFails().statusCode(503)
                .body("error", equalTo("SERVICE_UNAVAILABLE"))
                .body("serviceName", equalTo("switch"))
                .body("message", equalTo("Switch service is temporarily unavailable"));
        given().spec(GATEWAY).when().get("/health").then().statusCode(503)
                .body("status", equalTo("degraded")).body("services.switch", equalTo("unavailable"));
    }

    @Test
    @Tag("auth-down")
    void unavailableAuthorizationIsSwitchOwnedDecline() {
        // given
        String pan = freshPan();
        ObjectNode request = Data.authorization(pan);
        // when
        Response response = Api.faultPost(GATEWAY, "/api/transactions", request);
        // then — AuthorizationResponse.authUnavailable, not DeclineOutcome.SERVICE_UNAVAILABLE.
        Checks.declined(response, 200, request.path("stan").asText(), "05", "Authorization service unavailable", "0110");
        balance(pan, 10000);
    }

    @Test
    @Tag("cards-down")
    void unavailableCmsProducesAuthorizationServiceUnavailable() {
        // given — card read fails before its existence can matter, fixture needs no CMS access.
        ObjectNode request = Data.internalAuthorization("400000" + Data.digits(10));
        // when
        Response response = Api.faultPost(AUTH, "/api/internal/authorize", request);
        // then
        Checks.declined(response, 503, request.path("stan").asText(), "96", "SERVICE_UNAVAILABLE", "0100");
    }

    @Test
    @Tag("broker-down")
    void failedPublicationRollsBackAndNeverAppearsInSearch() {
        // given — broker stopped, CMS and Authorization still available by HTTP.
        String pan = freshPan();
        ObjectNode request = Data.authorization(pan);
        // when
        Response response = Api.faultPost(GATEWAY, "/api/transactions", request);
        // then — RouteService: publish failure after approval => rollback, code 96.
        Checks.declined(response, 200, request.path("stan").asText(), "96", "System error", "0110");
        await().atMost(DELIVERY_TIMEOUT).pollInterval(POLL).untilAsserted(() -> balance(pan, 10000));
        noTransactionDuringWindow(pan);
    }

    @Test
    @Tag("database-down")
    void loggerDatabaseUnavailableCurrentlyReturnsGeneric500WithoutRetry() {
        // given — only HTTP requests are made; no JDBC or database fixtures.
        ObjectNode tx = Data.transaction();
        // when
        Response response = Api.post(LOGGER, "/api/internal/log", tx);
        // then — transaction startup failure reaches handleInternalError, not handleDatabaseAccess.
        Checks.error(response, 500, "transaction-logger").body("error", equalTo("Internal server error"))
                .body("message", equalTo("Unexpected transaction logger error"))
                .body("retryAfterMs", equalTo("0"));
    }

    @Test
    @Tag("rate-limit")
    void gatewayRateLimitReturns429AndRetryAfterHeader() {
        // given — runner recreates Gateway with capacity=1 and refill=1; no forwarding-IP spoofing.
        ObjectNode request = Data.authorization(Data.unknownPan()).put("amount", 0);
        // when — validation would yield 400; the earlier rate filter must reject part of the burst.
        List<CompletableFuture<Response>> pending = IntStream.range(0, 24)
                .mapToObj(i -> CompletableFuture.supplyAsync(() -> Api.post(GATEWAY, "/api/transactions", request)))
                .toList();
        List<Response> rejected = pending.stream().map(CompletableFuture::join).filter(r -> r.statusCode() == 429).toList();
        // then
        assertFalse(rejected.isEmpty(), "capacity=1 must reject concurrent burst");
        rejected.forEach(response -> response.then().header("Retry-After", equalTo("1"))
                .body("error", equalTo("RATE_LIMIT_EXCEEDED"))
                .body("message", equalTo("Too many requests. Try again later."))
                .body("retryAfterMs", equalTo(1000)));
    }
}
