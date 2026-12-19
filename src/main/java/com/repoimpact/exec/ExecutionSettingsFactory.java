package com.repoimpact.exec;

import java.time.Duration;
import java.util.Locale;

/** Builds {@link ExecutionSettings} from configuration text, starting from the safe defaults of the chosen network mode. */
public final class ExecutionSettingsFactory {

    private ExecutionSettingsFactory() {
    }

    /**
     * @param mode          OFFLINE_CACHE (default when blank) or INTERNAL_MIRROR
     * @param dockerBinary  blank for {@code docker}
     * @param runtime       blank for the Docker default, or for example {@code runsc}
     * @throws IllegalArgumentException (without echoing values) when the result would not be accepted by {@link ExecutionSettings#validate()}
     */
    public static ExecutionSettings create(String mode, String image, String cacheVolume, String mirrorNetwork,
                                           String mirrorUrl, String dockerBinary, int timeoutMinutes, String runtime) {
        ExecutionSettings.NetworkMode networkMode;
        try {
            networkMode = blank(mode) ? ExecutionSettings.NetworkMode.OFFLINE_CACHE
                    : ExecutionSettings.NetworkMode.valueOf(mode.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Invalid execution setting: network mode must be OFFLINE_CACHE or INTERNAL_MIRROR");
        }
        ExecutionSettings base = networkMode == ExecutionSettings.NetworkMode.OFFLINE_CACHE
                ? ExecutionSettings.offline(clean(image), clean(cacheVolume))
                : ExecutionSettings.mirror(clean(image), clean(mirrorNetwork), clean(mirrorUrl));
        return new ExecutionSettings(blank(dockerBinary) ? base.dockerBinary() : dockerBinary.trim(), base.image(),
                Duration.ofMinutes(timeoutMinutes), base.cpus(), base.memory(), base.pidsLimit(), base.maxLogBytes(),
                base.maxResultBytes(), base.tmpSize(), base.workSize(), base.homeSize(), base.networkMode(),
                base.cacheVolume(), base.mirrorNetwork(), base.mirrorUrl(), blank(runtime) ? null : runtime.trim(),
                base.maxSelectedTests(), base.maxTreeBytes(), base.maxTreeFiles()).validate();
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    private static String clean(String s) {
        return blank(s) ? null : s.trim();
    }
}
