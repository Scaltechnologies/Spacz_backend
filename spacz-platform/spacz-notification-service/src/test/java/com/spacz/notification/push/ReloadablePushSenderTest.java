package com.spacz.notification.push;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Push follows the admin panel: new key, switch off, key removed, broken key, without a restart. */
class ReloadablePushSenderTest {

    private static final PushMessage MESSAGE = new PushMessage("Hi", "Body", null, Map.of(), "general", false);

    private final PushCredentialsSource source = mock(PushCredentialsSource.class);
    private final List<String> built = new ArrayList<>();

    /** A fake FCM client per key: "bad" keys fail to load, others send to every token. */
    private final Function<String, ReloadablePushSender.Active> factory = json -> {
        built.add(json);
        if (json.contains("bad")) {
            return null;
        }
        PushSender sender = mock(PushSender.class);
        when(sender.provider()).thenReturn("FCM");
        when(sender.enabled()).thenReturn(true);
        when(sender.send(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyList()))
                .thenAnswer(inv -> new PushResult(((List<?>) inv.getArgument(1)).size(), 0, java.util.Set.of()));
        return new ReloadablePushSender.Active(sender, null, json.replaceAll("\\W", ""));
    };

    private final ReloadablePushSender sender = new ReloadablePushSender(source, factory);

    @Test
    void disabledUntilAKeyIsConfigured() {
        when(source.current()).thenReturn(PushCredentials.none());
        assertThat(sender.enabled()).isFalse();
        assertThat(sender.provider()).isEqualTo("DISABLED");
        assertThat(sender.send(MESSAGE, List.of("t1"))).isEqualTo(PushResult.NONE);
        assertThat(sender.credentialsSource()).isEqualTo(PushCredentials.NONE);
        assertThat(built).isEmpty();
    }

    @Test
    void buildsTheClientOncePerKeyAndSwitchesWhenTheAdminUploadsANewOne() {
        when(source.current()).thenReturn(new PushCredentials("{keyA}", true, PushCredentials.ADMIN_PANEL));
        assertThat(sender.enabled()).isTrue();
        assertThat(sender.provider()).isEqualTo("FCM");
        assertThat(sender.send(MESSAGE, List.of("t1", "t2")).success()).isEqualTo(2);
        assertThat(sender.projectId()).isEqualTo("keyA");
        assertThat(sender.credentialsSource()).isEqualTo(PushCredentials.ADMIN_PANEL);
        assertThat(built).containsExactly("{keyA}");

        when(source.current()).thenReturn(new PushCredentials("{keyB}", true, PushCredentials.ADMIN_PANEL));
        assertThat(sender.projectId()).isEqualTo("keyB");
        assertThat(built).containsExactly("{keyA}", "{keyB}");
    }

    @Test
    void switchedOffOrRemovedKeyStopsPushAndSwitchingBackOnRebuilds() {
        when(source.current()).thenReturn(new PushCredentials("{keyA}", true, PushCredentials.ADMIN_PANEL));
        assertThat(sender.enabled()).isTrue();

        when(source.current()).thenReturn(new PushCredentials("{keyA}", false, PushCredentials.ADMIN_PANEL));
        assertThat(sender.enabled()).isFalse();
        assertThat(sender.projectId()).isNull();

        when(source.current()).thenReturn(new PushCredentials(null, true, PushCredentials.ADMIN_PANEL));
        assertThat(sender.enabled()).isFalse();

        when(source.current()).thenReturn(new PushCredentials("{keyA}", true, PushCredentials.ADMIN_PANEL));
        assertThat(sender.enabled()).isTrue();
        assertThat(built).containsExactly("{keyA}", "{keyA}");
    }

    @Test
    void aBrokenKeyDisablesPushWithoutRetryingOnEveryCall() {
        when(source.current()).thenReturn(new PushCredentials("{bad}", true, PushCredentials.ENVIRONMENT));
        assertThat(sender.enabled()).isFalse();
        assertThat(sender.send(MESSAGE, List.of("t1"))).isEqualTo(PushResult.NONE);
        assertThat(built).containsExactly("{bad}");

        when(source.current()).thenReturn(new PushCredentials("{good}", true, PushCredentials.ADMIN_PANEL));
        assertThat(sender.enabled()).isTrue();
    }
}
