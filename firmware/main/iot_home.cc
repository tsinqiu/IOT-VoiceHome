#include "iot_home.h"

#include <array>
#include <algorithm>
#include <memory>
#include <stdexcept>
#include <string_view>

#include <sdkconfig.h>

#include "application.h"
#include "assets.h"
#include "board.h"
#include "display.h"
#include "assets/lang_config.h"
#include "mcp_server.h"

namespace IotHome {
namespace {
constexpr std::array<std::string_view, 8> actions = {
    "home", "away", "light_on", "light_off", "fan_on", "fan_off",
    "curtain_open", "curtain_closed"
};

bool Enabled() {
#if defined(CONFIG_IOT_DESIGN_PI_URL) && defined(CONFIG_IOT_DESIGN_PI_TOKEN)
    return std::string_view(CONFIG_IOT_DESIGN_PI_URL).starts_with("http://") &&
           std::string_view(CONFIG_IOT_DESIGN_PI_TOKEN).size() >= 16;
#else
    return false;
#endif
}

std::string Request(const char* action, [[maybe_unused]] bool local_voice = false) {
#if defined(CONFIG_IOT_DESIGN_PI_URL) && defined(CONFIG_IOT_DESIGN_PI_TOKEN)
    if (!Enabled()) {
        throw std::runtime_error("树莓派控制尚未配置");
    }
    auto http = Board::GetInstance().GetNetwork()->CreateHttp(3);
    http->SetTimeout(1800);
    http->SetHeader("Authorization", std::string("Bearer ") + CONFIG_IOT_DESIGN_PI_TOKEN);
    std::string url = CONFIG_IOT_DESIGN_PI_URL;
    const char* method = "GET";
    if (action != nullptr) {
        if (std::find(actions.begin(), actions.end(), std::string_view(action)) == actions.end()) {
            throw std::runtime_error("未知的智能家居指令");
        }
        method = "POST";
        url += "/api/action";
        http->SetHeader("Content-Type", "application/json");
        const char* source = local_voice ? "peacego_offline" : "peacego";
        http->SetContent(std::string("{\"source\":\"") + source + "\",\"action\":\"" + action + "\"}");
    } else {
        url += "/api/status";
    }
    if (!http->Open(method, url)) {
        throw std::runtime_error("无法连接树莓派");
    }
    const int status = http->GetStatusCode();
    auto body = http->ReadAll();
    http->Close();
    if (status != 200) {
        throw std::runtime_error("树莓派请求失败 HTTP " + std::to_string(status));
    }
    return body;
#else
    throw std::runtime_error("树莓派控制尚未配置");
#endif
}
}

void RegisterTools(McpServer& server) {
    if (!Enabled()) {
        return;
    }
    server.AddTool("self.home.execute",
        "执行本地智能家居指令。action 只允许 home(回家模式)、away(离家模式)、"
        "light_on(开灯)、light_off(关灯)、fan_on(开风扇)、fan_off(关风扇)、"
        "curtain_open(开窗帘)、curtain_closed(关窗帘)。"
        "调用一次并根据树莓派回执告诉用户结果。窗帘状态为已下发的位置。",
        PropertyList({Property("action", kPropertyTypeString)}),
        [](const PropertyList& properties) -> ReturnValue {
            const auto action = properties["action"].value<std::string>();
            return Request(action.c_str());
        });
    server.AddTool("self.home.get_status",
        "查询树莓派上的灯、风扇、窗帘指令状态和环境传感器。"
        "模拟量是电压，未经标定不得说成摄氏度或照度。",
        PropertyList(), [](const PropertyList&) -> ReturnValue { return Request(nullptr); });
}

void RunOfflineAction(const std::string& action) {
    auto& app = Application::GetInstance();
    auto* display = Board::GetInstance().GetDisplay();
    try {
        const auto response = Request(action.c_str(), true);
        std::unique_ptr<cJSON, decltype(&cJSON_Delete)> object(cJSON_Parse(response.c_str()), cJSON_Delete);
        const auto* message = cJSON_GetObjectItem(object.get(), "message");
        if (!cJSON_IsTrue(cJSON_GetObjectItem(object.get(), "ok")) || !cJSON_IsString(message)) {
            throw std::runtime_error("执行结果无法确认");
        }
        display->ShowNotification(message->valuestring);
        void* ptr = nullptr;
        size_t size = 0;
        if (Assets::GetInstance().GetAssetData("iot_ok.ogg", ptr, size)) {
            app.PlaySound(std::string_view(static_cast<const char*>(ptr), size));
        } else {
            app.PlaySound(Lang::Sounds::OGG_SUCCESS);
        }
    } catch (const std::exception& error) {
        display->ShowNotification(error.what());
        void* ptr = nullptr;
        size_t size = 0;
        if (Assets::GetInstance().GetAssetData("iot_failed.ogg", ptr, size)) {
            app.PlaySound(std::string_view(static_cast<const char*>(ptr), size));
        } else {
            app.PlaySound(Lang::Sounds::OGG_POPUP);
        }
    }
}
}
