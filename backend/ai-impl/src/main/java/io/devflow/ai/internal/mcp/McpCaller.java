package io.devflow.ai.internal.mcp;

import io.devflow.common.security.AuthenticatedActor;
import java.util.UUID;

/** A caller whose personal access token is known. An MCP session then belongs to the token as well as to the user. */
public interface McpCaller extends AuthenticatedActor {

    UUID tokenId();
}
