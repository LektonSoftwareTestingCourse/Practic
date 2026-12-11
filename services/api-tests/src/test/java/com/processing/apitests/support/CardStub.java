package com.processing.apitests.support;

import com.fasterxml.jackson.databind.node.ObjectNode;

import java.time.Instant;
import java.time.YearMonth;
import java.util.UUID;

import static com.processing.apitests.support.Api.*;
import static org.hamcrest.Matchers.*;

/** HTTP-only controlled CMS dependency, for unreachable technical failures in real Authorization. */
public final class CardStub {
    private CardStub() { }

    public static ObjectNode active(String pan) {
        return Data.object().put("id", UUID.randomUUID().toString()).put("pan", pan).put("bin", "400000")
                .put("cardholderName", "API TEST").put("expiryDate", YearMonth.now().plusYears(3).toString())
                .put("status", "ACTIVE").put("currencyCode", "643").put("dailyLimit", 10000)
                .put("monthlyLimit", 100000).put("availableBalance", 10000).put("issuerId", "ISS001")
                .put("createdAt", Instant.now().toString());
    }

    public static void respond(String method, String path, int status, ObjectNode body) {
        ObjectNode mapping = Data.object();
        mapping.putObject("request").put("method", method).put("urlPath", path);
        ObjectNode response = mapping.putObject("response").put("status", status);
        response.putObject("headers").put("Content-Type", "application/json");
        response.set("jsonBody", body);
        org.awaitility.Awaitility.await().atMost(DELIVERY_TIMEOUT).pollInterval(POLL).ignoreExceptions()
                .untilAsserted(() -> Api.post(STUB, "/__admin/mappings", mapping).then().statusCode(201)
                        .body("id", notNullValue()));
    }
}
