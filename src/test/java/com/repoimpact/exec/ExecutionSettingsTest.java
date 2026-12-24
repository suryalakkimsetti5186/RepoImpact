package com.repoimpact.exec;

import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ExecutionSettingsTest {

    private static final String IMAGE = "repoimpact/runner:1.0.0";

    private static ExecutionSettings offline() {
        return ExecutionSettings.offline(IMAGE, "repoimpact-m2");
    }

    @Test
    void defaultsAreValid() {
        assertDoesNotThrow(() -> offline().validate());
        assertDoesNotThrow(() -> ExecutionSettings.mirror(IMAGE, "sandbox-net", "http://nexus:8081/repository/maven-public/").validate());
    }

    @Test
    void latestOrUnpinnedImagesAreRefused() {
        assertThrows(IllegalArgumentException.class, () -> ExecutionSettings.offline("repoimpact/runner:latest", "v").validate());
        assertThrows(IllegalArgumentException.class, () -> ExecutionSettings.offline("repoimpact/runner", "v").validate());
        assertDoesNotThrow(() -> ExecutionSettings.offline("repoimpact/runner@sha256:" + "a".repeat(64), "v").validate());
    }

    @Test
    void imageNamesThatCouldInjectOptionsAreRefused() {
        assertThrows(IllegalArgumentException.class, () -> ExecutionSettings.offline("--privileged:1", "v").validate());
        assertThrows(IllegalArgumentException.class, () -> ExecutionSettings.offline("img:1 --privileged", "v").validate());
        assertThrows(IllegalArgumentException.class, () -> ExecutionSettings.offline("img:1;rm", "v").validate());
    }

    @Test
    void offlineModeNeedsACacheVolume() {
        assertThrows(IllegalArgumentException.class, () -> ExecutionSettings.offline(IMAGE, null).validate());
        assertThrows(IllegalArgumentException.class, () -> ExecutionSettings.offline(IMAGE, "../etc").validate());
    }

    @Test
    void mirrorModeNeedsADedicatedNetworkNotHostBridgeOrNone() {
        for (String net : new String[]{"host", "bridge", "none"}) {
            assertThrows(IllegalArgumentException.class,
                    () -> ExecutionSettings.mirror(IMAGE, net, "http://nexus:8081/").validate(), net);
        }
        assertThrows(IllegalArgumentException.class, () -> ExecutionSettings.mirror(IMAGE, "sandbox-net", "ftp://x").validate());
        assertThrows(IllegalArgumentException.class, () -> ExecutionSettings.mirror(IMAGE, "sandbox-net", "http://x y").validate());
    }

    @Test
    void limitsAreBounded() {
        ExecutionSettings base = offline();
        assertThrows(IllegalArgumentException.class, () -> withTimeout(base, Duration.ofSeconds(1)).validate());
        assertThrows(IllegalArgumentException.class, () -> withTimeout(base, Duration.ofHours(5)).validate());
        assertThrows(IllegalArgumentException.class, () -> new ExecutionSettings(base.dockerBinary(), IMAGE, base.timeout(),
                0.0, base.memory(), base.pidsLimit(), base.maxLogBytes(), base.maxResultBytes(), base.tmpSize(),
                base.workSize(), base.homeSize(), base.networkMode(), base.cacheVolume(), null, null, null,
                base.maxSelectedTests(), base.maxTreeBytes(), base.maxTreeFiles()).validate());
        assertThrows(IllegalArgumentException.class, () -> new ExecutionSettings(base.dockerBinary(), IMAGE, base.timeout(),
                2.0, "lots", base.pidsLimit(), base.maxLogBytes(), base.maxResultBytes(), base.tmpSize(),
                base.workSize(), base.homeSize(), base.networkMode(), base.cacheVolume(), null, null, null,
                base.maxSelectedTests(), base.maxTreeBytes(), base.maxTreeFiles()).validate());
    }

    @Test
    void messagesNameTheSettingButNeverEchoTheValue() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> ExecutionSettings.mirror(IMAGE, "sandbox-net", "ftp://user:secret-password@host").validate());
        assertTrue(!e.getMessage().contains("secret-password"));
    }

    private static ExecutionSettings withTimeout(ExecutionSettings b, Duration t) {
        return new ExecutionSettings(b.dockerBinary(), b.image(), t, b.cpus(), b.memory(), b.pidsLimit(), b.maxLogBytes(),
                b.maxResultBytes(), b.tmpSize(), b.workSize(), b.homeSize(), b.networkMode(), b.cacheVolume(), null, null,
                null, b.maxSelectedTests(), b.maxTreeBytes(), b.maxTreeFiles());
    }
}
