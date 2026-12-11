package com.processing.apitests;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.processing.apitests.support.Api;
import com.processing.apitests.support.CardStub;
import com.processing.apitests.support.Checks;
import com.processing.apitests.support.Data;
import io.restassured.response.Response;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import static com.processing.apitests.support.Api.*;
import static org.hamcrest.Matchers.*;

/** Real Authorization, controlled CMS HTTP responses. NOT end-to-end proof for CMS internals. */
@Tag("fault")
class TechnicalDeclinesApiTest {
    @Test
    @Tag("technical-stub")
    void cms402AndBlockedStateReachSameOutcomeViaDifferentPaths() {
        // given — second path to CARD_BLOCKED: CMS HTTP 402 rather than status=BLOCKED.
        String pan = "400000" + Data.digits(10);
        CardStub.respond("GET", "/api/cards/" + pan, 402, Data.object().put("message", "Payment required"));
        ObjectNode request = Data.internalAuthorization(pan);
        // when
        Response response = Api.post(AUTH, "/api/internal/authorize", request);
        // then
        Checks.declined(response, 403, request.path("stan").asText(), "05", "CARD_BLOCKED", "0100");
    }

    @Test
    @Tag("technical-stub")
    void nullCardStatusIsUnknownReasonNotInactive() {
        // given
        String pan = "400000" + Data.digits(10);
        CardStub.respond("GET", "/api/cards/" + pan, 200, CardStub.active(pan).putNull("status"));
        ObjectNode request = Data.internalAuthorization(pan);
        // when
        Response response = Api.post(AUTH, "/api/internal/authorize", request);
        // then
        Checks.declined(response, 400, request.path("stan").asText(), "05", "UNKNOWN_REASON", "0100");
    }

    @Test
    @Tag("technical-stub")
    void unexpectedReserveStatusHasReservationFailedReason() {
        // given — 418 deliberately selects ReserveException, not generic CMS 5xx/unavailable.
        String pan = "400000" + Data.digits(10);
        CardStub.respond("GET", "/api/cards/" + pan, 200, CardStub.active(pan));
        CardStub.respond("POST", "/api/cards/" + pan + "/reserve", 418, Data.object().put("message", "injected reserve failure"));
        ObjectNode request = Data.internalAuthorization(pan);
        // when
        Response response = Api.post(AUTH, "/api/internal/authorize", request);
        // then
        Checks.declined(response, 503, request.path("stan").asText(), "96", "RESERVATION_FAILED", "0100");
    }

    @Test
    @Tag("technical-stub")
    void unexpectedRollbackStatusHasRollbackFailedReason() {
        // given
        String pan = "400000" + Data.digits(10);
        CardStub.respond("POST", "/api/cards/" + pan + "/rollback", 418, Data.object().put("message", "injected rollback failure"));
        ObjectNode request = Data.rollback(pan, Data.digits(12), 100);
        // when
        Response response = Api.post(AUTH, "/api/internal/rollback", request);
        // then — actual mapping in AuthControllerImpl is 503, Swagger's 500 is inconsistent.
        response.then().statusCode(503).body("status", equalTo("DECLINED"))
                .body("responseCode", equalTo("96")).body("declineReason", equalTo("ROLLBACK_FAILED"));
    }

    @Test
    @Tag("stub-database-down")
    void databaseFailureBeforeTransactionalMethodReturnsSpring500() {
        // given — CMS double remains available while runner has stopped PostgreSQL.
        String pan = "400000" + Data.digits(10);
        CardStub.respond("GET", "/api/cards/" + pan, 200, CardStub.active(pan));
        ObjectNode request = Data.internalAuthorization(pan);
        // when
        Response response = Api.post(AUTH, "/api/internal/authorize", request);
        // then — opening the transaction fails before the DB_UNAVAILABLE branch can run.
        response.then().statusCode(500).contentType("application/json")
                .body("status", equalTo(500)).body("error", equalTo("Internal Server Error"))
                .body("path", equalTo("/api/internal/authorize")).body("timestamp", notNullValue())
                .body("containsKey('message')", equalTo(false))
                .body("containsKey('responseCode')", equalTo(false));
    }
}
