package com.sharecamera;

import static org.assertj.core.api.Assertions.assertThat;

import com.sharecamera.auth.ProviderUnlinkService;
import com.sharecamera.auth.TokenCipher;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * Withdrawal disconnects the app from the user's Kakao / Apple account. The provider calls
 * are stubbed; configured retry interval is 1 hour, give-up period 7 days.
 */
class ProviderUnlinkTest extends IntegrationTest {

    @Autowired
    ProviderUnlinkService unlinkService;

    @Autowired
    TokenCipher cipher;

    @AfterEach
    void resetStub() {
        providerAccounts.kakaoEnabled = true;
        providerAccounts.appleEnabled = true;
        providerAccounts.failUnlink = false;
        providerAccounts.failExchange = false;
    }

    @Test
    void withdrawingUnlinksTheKakaoAccount() throws Exception {
        String kakaoId = uniqueProviderUserId();
        Session session = login("kakao", kakaoId);

        assertThat(delete("/v1/me", session.accessToken(), null).status()).isEqualTo(204);

        assertThat(providerAccounts.kakaoUnlinked).contains(kakaoId);
        Map<String, Object> row = unlinkRow(session.userId());
        assertThat(row.get("provider")).isEqualTo("kakao");
        assertThat(row.get("done_at")).isNotNull();
        // The identifier is erased once the provider confirmed.
        assertThat(row.get("payload")).isNull();
        assertThat(identityCount(session.userId())).isZero();
    }

    @Test
    void appleLoginWithAnAuthorizationCodeStoresTheRefreshTokenEncryptedAndWithdrawalRevokesIt() throws Exception {
        String appleId = uniqueProviderUserId();
        Session session = login("apple", appleId, "code:" + appleId);
        String refreshToken = providerAccounts.appleRefreshTokens.get(appleId);
        assertThat(refreshToken).isNotNull();
        String stored = storedAppleToken(session.userId());
        // Encrypted at rest: the column does not hold the token, but decrypts to it.
        assertThat(stored).isNotNull().doesNotContain(refreshToken);
        assertThat(cipher.decrypt(stored)).isEqualTo(refreshToken);

        // A later login without a code keeps the stored token; one with a code replaces it.
        login("apple", appleId);
        assertThat(storedAppleToken(session.userId())).isEqualTo(stored);
        Session again = login("apple", appleId, "code:" + appleId);
        assertThat(again.userId()).isEqualTo(session.userId());
        String latest = providerAccounts.appleRefreshTokens.get(appleId);
        assertThat(cipher.decrypt(storedAppleToken(session.userId()))).isEqualTo(latest);

        assertThat(delete("/v1/me", again.accessToken(), null).status()).isEqualTo(204);

        assertThat(providerAccounts.appleRevoked).contains(latest);
        Map<String, Object> row = unlinkRow(session.userId());
        assertThat(row.get("provider")).isEqualTo("apple");
        assertThat(row.get("done_at")).isNotNull();
        assertThat(row.get("payload")).isNull();
    }

    @Test
    void anAuthorizationCodeOfAnotherAppleAccountIsNotStored() throws Exception {
        String appleId = uniqueProviderUserId();

        Session session = login("apple", appleId, "code:" + uniqueProviderUserId());

        assertThat(storedAppleToken(session.userId())).isNull();
    }

    @Test
    void loginAndWithdrawalWorkWhenAppleCannotBeReachedOrIsNotConfigured() throws Exception {
        // Token endpoint down: the login succeeds without a stored token.
        providerAccounts.failExchange = true;
        String appleId = uniqueProviderUserId();
        Session session = login("apple", appleId, "code:" + appleId);
        assertThat(storedAppleToken(session.userId())).isNull();
        // Nothing to revoke with: withdrawal succeeds and queues nothing.
        assertThat(delete("/v1/me", session.accessToken(), null).status()).isEqualTo(204);
        assertThat(unlinkRows(session.userId())).isEmpty();

        // Apple keys not configured: the code is ignored.
        providerAccounts.failExchange = false;
        providerAccounts.appleEnabled = false;
        String otherId = uniqueProviderUserId();
        Session other = login("apple", otherId, "code:" + otherId);
        assertThat(storedAppleToken(other.userId())).isNull();
        assertThat(providerAccounts.appleRefreshTokens).doesNotContainKey(otherId);
        assertThat(delete("/v1/me", other.accessToken(), null).status()).isEqualTo(204);
        assertThat(unlinkRows(other.userId())).isEmpty();
    }

    @Test
    void withoutTheKakaoAdminKeyWithdrawalSkipsTheUnlink() throws Exception {
        providerAccounts.kakaoEnabled = false;
        String kakaoId = uniqueProviderUserId();
        Session session = login("kakao", kakaoId);

        assertThat(delete("/v1/me", session.accessToken(), null).status()).isEqualTo(204);

        assertThat(providerAccounts.kakaoUnlinked).doesNotContain(kakaoId);
        assertThat(unlinkRows(session.userId())).isEmpty();
        assertThat(identityCount(session.userId())).isZero();
    }

    @Test
    void aFailedUnlinkDoesNotFailTheWithdrawalAndIsRetried() throws Exception {
        providerAccounts.failUnlink = true;
        String kakaoId = uniqueProviderUserId();
        Session session = login("kakao", kakaoId);

        // Withdrawal succeeds locally although Kakao is down.
        assertThat(delete("/v1/me", session.accessToken(), null).status()).isEqualTo(204);
        assertThat(identityCount(session.userId())).isZero();
        assertError(get("/v1/me", session.accessToken()), 401, "UNAUTHORIZED");
        Map<String, Object> waiting = unlinkRow(session.userId());
        assertThat(waiting.get("done_at")).isNull();
        assertThat(waiting.get("attempts")).isEqualTo(1);
        assertThat(waiting.get("payload")).isEqualTo(kakaoId);

        // Not due yet: the retry job leaves it alone.
        providerAccounts.failUnlink = false;
        unlinkService.retryDue(Instant.now().plus(Duration.ofMinutes(30)));
        assertThat(providerAccounts.kakaoUnlinked).doesNotContain(kakaoId);

        unlinkService.retryDue(Instant.now().plus(Duration.ofMinutes(61)));

        assertThat(providerAccounts.kakaoUnlinked).containsOnlyOnce(kakaoId);
        Map<String, Object> done = unlinkRow(session.userId());
        assertThat(done.get("done_at")).isNotNull();
        assertThat(done.get("payload")).isNull();
        assertThat(done.get("attempts")).isEqualTo(2);
        // A finished unlink is not called again.
        unlinkService.retryDue(Instant.now().plus(Duration.ofDays(1)));
        assertThat(providerAccounts.kakaoUnlinked).containsOnlyOnce(kakaoId);
    }

    @Test
    void anUnlinkThatKeepsFailingIsGivenUpAndHandedToTheOperator() throws Exception {
        providerAccounts.failUnlink = true;
        String appleId = uniqueProviderUserId();
        Session session = login("apple", appleId, "code:" + appleId);
        assertThat(delete("/v1/me", session.accessToken(), null).status()).isEqualTo(204);
        UUID unlinkId = (UUID) unlinkRow(session.userId()).get("id");

        // Still inside the 7 days: keeps trying, keeps the (encrypted) token.
        unlinkService.retryDue(Instant.now().plus(Duration.ofDays(6)));
        assertThat(unlinkRow(session.userId()).get("gave_up_at")).isNull();
        assertThat(unlinkRow(session.userId()).get("payload")).isNotNull();
        assertThat(operatorNotices.unlinkNotices).noneMatch(n -> n.unlinkId().equals(unlinkId));

        unlinkService.retryDue(Instant.now().plus(Duration.ofDays(8)));

        Map<String, Object> row = unlinkRow(session.userId());
        assertThat(row.get("gave_up_at")).isNotNull();
        assertThat(row.get("done_at")).isNull();
        // Nothing of the withdrawn user's login is kept after giving up.
        assertThat(row.get("payload")).isNull();
        assertThat(operatorNotices.unlinkNotices)
                .filteredOn(n -> n.unlinkId().equals(unlinkId))
                .singleElement()
                .satisfies(notice -> {
                    assertThat(notice.userId()).hasToString(session.userId());
                    assertThat(notice.provider()).isEqualTo("apple");
                    assertThat(notice.attempts()).isEqualTo(3);
                });
        // Given up means given up: no further attempts, no second notice.
        providerAccounts.failUnlink = false;
        unlinkService.retryDue(Instant.now().plus(Duration.ofDays(9)));
        assertThat(providerAccounts.appleRevoked).doesNotContain(providerAccounts.appleRefreshTokens.get(appleId));
        assertThat(operatorNotices.unlinkNotices).filteredOn(n -> n.unlinkId().equals(unlinkId)).hasSize(1);
    }

    private List<Map<String, Object>> unlinkRows(String userId) {
        return jdbc.sql("SELECT * FROM provider_unlinks WHERE user_id = :userId")
                .param("userId", UUID.fromString(userId))
                .query()
                .listOfRows();
    }

    private Map<String, Object> unlinkRow(String userId) {
        List<Map<String, Object>> rows = unlinkRows(userId);
        assertThat(rows).hasSize(1);
        return rows.get(0);
    }

    private String storedAppleToken(String userId) {
        return jdbc.sql("SELECT apple_refresh_token_enc FROM auth_identities WHERE user_id = :userId")
                .param("userId", UUID.fromString(userId))
                .query((rs, n) -> rs.getString(1))
                .list()
                .get(0);
    }

    private int identityCount(String userId) {
        return jdbc.sql("SELECT count(*) FROM auth_identities WHERE user_id = :userId")
                .param("userId", UUID.fromString(userId))
                .query(Integer.class)
                .single();
    }
}
