package com.spacz.notification.push;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Starts the service with the real push sender (other tests mock it), so a wiring mistake such as
 * Spring not knowing which constructor to use fails here instead of at startup in production.
 */
@SpringBootTest
@ActiveProfiles("test")
class PushSenderWiringTest {

    @Autowired
    private PushSender pushSender;

    @Test
    void realPushSenderIsWiredAndOffWithoutCredentials() {
        assertThat(pushSender).isInstanceOf(ReloadablePushSender.class);
        assertThat(pushSender.enabled()).isFalse();
    }
}
