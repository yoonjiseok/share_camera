package com.sharecamera;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;

import com.sharecamera.auth.PinHasher;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Password hashing is slow on purpose: it must not hold the database or pile up. */
@TestPropertySource(
        properties = {
            "app.pin.max-concurrent-hashes=1",
            "app.pin.hash-wait=200ms",
            "app.rate-limit.set-pin.max=3"
        })
class HashLimitTest extends IntegrationTest {

    private static final String PIN = "482915";

    @MockitoSpyBean
    PinHasher hasher;

    @Test
    void joiningHashesOutsideAnyTransaction() throws Exception {
        List<Boolean> inTransaction = new CopyOnWriteArrayList<>();
        doAnswer(call -> {
                    inTransaction.add(TransactionSynchronizationManager.isActualTransactionActive());
                    return call.callRealMethod();
                })
                .when(hasher)
                .hash(anyString());
        Session owner = newUser("방장");
        String code = createInvite(owner, createRoom(owner, "우리 방"));

        assertThat(joinWithPin(code).status()).isEqualTo(200);

        assertThat(inTransaction).containsExactly(false);
    }

    @Test
    void aFullRoomIsAnsweredWithoutHashing() throws Exception {
        List<String> hashed = new CopyOnWriteArrayList<>();
        doAnswer(call -> {
                    hashed.add("hash");
                    return call.callRealMethod();
                })
                .when(hasher)
                .hash(anyString());
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "우리 방");
        seedMembers(roomId, 5);

        assertError(joinWithPin(createInvite(owner, roomId)), 409, "ROOM_FULL");

        assertThat(hashed).isEmpty();
    }

    @Test
    void onlySoManyPasswordsAreHashedAtOnce() throws Exception {
        CountDownLatch busy = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicBoolean first = new AtomicBoolean(true);
        doAnswer(call -> {
                    if (first.getAndSet(false)) {
                        busy.countDown();
                        release.await(30, TimeUnit.SECONDS);
                    }
                    return call.callRealMethod();
                })
                .when(hasher)
                .hash(anyString());
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "우리 방");
        String code = createInvite(owner, roomId);
        Session guest = newGuest("하객", roomId, owner);
        code = createInvite(owner, roomId);
        String link = code;
        CompletableFuture<Response> slow = CompletableFuture.supplyAsync(() -> {
            try {
                return joinWithPin(link);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        assertThat(busy.await(10, TimeUnit.SECONDS)).isTrue();

        try {
            assertError(joinWithPin(link), 429, "RATE_LIMITED");
            assertError(put("/v1/me/pin", guest.accessToken(), Map.of("pin", PIN)), 429, "RATE_LIMITED");
            assertError(
                    post("/v1/invites/" + link + "/recover", null, Map.of("userId", guest.userId(), "pin", PIN)),
                    429,
                    "RATE_LIMITED");
        } finally {
            release.countDown();
        }
        assertThat(slow.get(30, TimeUnit.SECONDS).status()).isEqualTo(200);
        assertThat(joinWithPin(link).status()).isEqualTo(200);
    }

    @Test
    void settingThePasswordIsRateLimited() throws Exception {
        Session owner = newUser("방장");
        Session guest = newGuest("하객", createRoom(owner, "우리 방"), owner);
        for (int i = 0; i < 3; i++) {
            assertThat(put("/v1/me/pin", guest.accessToken(), Map.of("pin", PIN)).status())
                    .isEqualTo(204);
        }

        assertError(put("/v1/me/pin", guest.accessToken(), Map.of("pin", PIN)), 429, "RATE_LIMITED");
    }

    private final AtomicInteger joins = new AtomicInteger();

    /** A new name each time: one room cannot hold two of the same. */
    private Response joinWithPin(String code) throws Exception {
        return post(
                "/v1/invites/" + code + "/join",
                null,
                Map.of("nickname", "비번" + joins.getAndIncrement(), "profileColor", "#3366FF", "ageConfirmed", true, "pin", PIN));
    }
}
