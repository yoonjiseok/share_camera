package com.sharecamera.subscription;

import com.fasterxml.jackson.databind.JsonNode;
import com.sharecamera.config.AppProperties;
import java.net.http.HttpClient;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Map;
import java.util.Optional;
import org.springframework.http.HttpHeaders;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/**
 * RevenueCat REST API v1, "Get or Create Customer": GET {api-url}/subscribers/{app_user_id}
 * with "Authorization: Bearer {secret API key}".
 *
 * Fields read from the response: subscriber.subscriptions.{product_id}.expires_date
 * (ISO 8601) and subscriber.subscriptions.{product_id}.store.
 *
 * Note: this endpoint creates the customer in RevenueCat when the app user id is unknown.
 * It is only called for payers of existing subscriptions, who are known to RevenueCat.
 *
 * Never logs the API key.
 */
@Component
public class RemoteRevenueCatClient implements RevenueCatClient {

    private static final Duration HTTP_TIMEOUT = Duration.ofSeconds(10);

    private final String apiKey;
    private final String apiUrl;
    private final RestClient restClient;

    public RemoteRevenueCatClient(AppProperties properties) {
        this.apiKey = properties.subscription().revenuecatApiKey();
        String url = properties.subscription().revenuecatApiUrl();
        this.apiUrl = url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(HTTP_TIMEOUT).build());
        requestFactory.setReadTimeout(HTTP_TIMEOUT);
        this.restClient = RestClient.builder().requestFactory(requestFactory).build();
    }

    @Override
    public boolean enabled() {
        return apiKey != null && !apiKey.isBlank();
    }

    @Override
    public Optional<StoreSubscription> findSubscription(String appUserId, String productId) {
        JsonNode body = restClient.get()
                .uri(apiUrl + "/subscribers/{appUserId}", appUserId)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + apiKey)
                .retrieve()
                .body(JsonNode.class);
        return parse(body, productId);
    }

    /** Visible for tests: picks the product's subscription out of a v1 customer response. */
    public static Optional<StoreSubscription> parse(JsonNode body, String productId) {
        if (body == null) {
            return Optional.empty();
        }
        JsonNode subscriptions = body.path("subscriber").path("subscriptions");
        JsonNode subscription = subscriptions.get(productId);
        if (subscription == null) {
            // Google Play: the webhook's product_id can be "{product}:{base plan}" while the
            // customer response is keyed by the product alone, or the other way round.
            String wanted = productPart(productId);
            for (Map.Entry<String, JsonNode> field : subscriptions.properties()) {
                if (productPart(field.getKey()).equals(wanted)) {
                    subscription = field.getValue();
                    break;
                }
            }
        }
        if (subscription == null) {
            return Optional.empty();
        }
        JsonNode expires = subscription.get("expires_date");
        if (expires == null || !expires.isTextual()) {
            return Optional.empty();
        }
        try {
            return Optional.of(new StoreSubscription(
                    subscription.path("store").asText(""), Instant.parse(expires.asText())));
        } catch (DateTimeParseException e) {
            return Optional.empty();
        }
    }

    private static String productPart(String productId) {
        int colon = productId.indexOf(':');
        return colon < 0 ? productId : productId.substring(0, colon);
    }
}
