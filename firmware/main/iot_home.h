#pragma once

#include <string>

class McpServer;

namespace IotHome {
void RegisterTools(McpServer& server);
void RunOfflineAction(const std::string& action);
}
