package io.devflow.split;

import io.devflow.split.auth.LiveInternalAuthDecisionService;
import io.devflow.split.fixture.AuthBootstrapCli;
import java.util.Arrays;

public final class AuthApplication {
    public static void main(String[] args) throws Exception {
        if (args.length > 0 && "bootstrap".equals(args[0])) {
            int exitCode = AuthBootstrapCli.run(Arrays.copyOfRange(args, 1, args.length));
            if (exitCode != 0) {
                System.exit(exitCode);
            }
            return;
        }
        Database.launch("auth", 4, args, (data, beans) -> beans.registerSingleton(
                "liveAuthDecisions", LiveInternalAuthDecisionService.forRuntime(data)));
    }
}
