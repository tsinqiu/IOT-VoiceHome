#include "assets.h"
#include "board.h"
#include "display.h"
#include "application.h"
#include "settings.h"
#include "lvgl_theme.h"
#include "emote_display.h"
#include "expression_emote.h"
#if HAVE_LVGL
#include "display/lcd_display.h"
#include <spi_flash_mmap.h>
#endif

#include <algorithm>
#include <cstdio>
#include <cstring>
#include <esp_log.h>
#include <esp_timer.h>
#include <esp_heap_caps.h>
#include <freertos/FreeRTOS.h>
#include <freertos/task.h>
#include <cbin_font.h>


#define TAG "Assets"
#define PARTITION_LABEL "assets"

struct mmap_assets_table {
    char asset_name[32];          /*!< Name of the asset */
    uint32_t asset_size;          /*!< Size of the asset */
    uint32_t asset_offset;        /*!< Offset of the asset */
    uint16_t asset_width;         /*!< Width of the asset */
    uint16_t asset_height;        /*!< Height of the asset */
};

Assets::Assets() {
#if HAVE_LVGL
    strategy_ = std::make_unique<Assets::LvglStrategy>();
#else
    strategy_ = std::make_unique<Assets::EmoteStrategy>();
#endif
    // Initialize the partition
    InitializePartition();
}

Assets::~Assets() {
    UnApplyPartition();
}

bool Assets::FindPartition(Assets* assets) {
    assets->partition_ = esp_partition_find_first(ESP_PARTITION_TYPE_ANY, ESP_PARTITION_SUBTYPE_ANY, PARTITION_LABEL);
    if (assets->partition_ == nullptr) {
        ESP_LOGI(TAG, "No assets partition found");
        return false;
    }
    return true;
}

bool Assets::Apply(bool refresh_display_theme) {
    return strategy_ ? strategy_->Apply(this, refresh_display_theme) : false;
}

bool Assets::InitializePartition() {
    return strategy_ ? strategy_->InitializePartition(this) : false;
}

void Assets::UnApplyPartition() {
    if (strategy_) {
        strategy_->UnApplyPartition(this);
    }
}

bool Assets::GetAssetData(const std::string& name, void*& ptr, size_t& size) {
    return strategy_ ? strategy_->GetAssetData(this, name, ptr, size) : false;
}

bool Assets::LoadSrmodelsFromIndex(Assets* assets, cJSON* root) {
    void* ptr = nullptr;
    size_t size = 0;
    bool need_delete_root = false;

    // If root is not provided, parse index.json
    if (root == nullptr) {
        if (!assets->GetAssetData("index.json", ptr, size)) {
            ESP_LOGE(TAG, "The index.json file is not found");
            return false;
        }

        root = cJSON_ParseWithLength(static_cast<char*>(ptr), size);
        if (root == nullptr) {
            ESP_LOGE(TAG, "The index.json file is not valid");
            return false;
        }
        need_delete_root = true;
    }

    cJSON* srmodels = cJSON_GetObjectItem(root, "srmodels");
    if (cJSON_IsString(srmodels)) {
        std::string srmodels_file = srmodels->valuestring;
        if (assets->GetAssetData(srmodels_file, ptr, size)) {
            if (assets->models_list_ != nullptr) {
                esp_srmodel_deinit(assets->models_list_);
                assets->models_list_ = nullptr;
            }
            assets->models_list_ = srmodel_load(static_cast<uint8_t*>(ptr));
            if (assets->models_list_ != nullptr) {
                auto& app = Application::GetInstance();
                app.GetAudioService().SetModelsList(assets->models_list_);
                if (need_delete_root) {
                    cJSON_Delete(root);
                }
                return true;
            } else {
                ESP_LOGE(TAG, "Failed to load srmodels.bin");
            }
        } else {
            ESP_LOGE(TAG, "The srmodels file %s is not found", srmodels_file.c_str());
        }
    }

    if (need_delete_root) {
        cJSON_Delete(root);
    }
    return false;
}

#if HAVE_LVGL
uint32_t Assets::LvglStrategy::CalculateChecksum(const char* data, uint32_t length) {
    uint32_t checksum = 0;
    for (uint32_t i = 0; i < length; i++) {
        checksum += data[i];
    }
    return checksum & 0xFFFF;
}

bool Assets::LvglStrategy::InitializePartition(Assets* assets) {
    assets->partition_valid_ = false;
    assets_.clear();

    if (!Assets::FindPartition(assets)) {
        return false;
    }

    int free_pages = spi_flash_mmap_get_free_pages(SPI_FLASH_MMAP_DATA);
    uint32_t storage_size = free_pages * 64 * 1024;
    ESP_LOGI(TAG, "The storage free size is %ld KB", storage_size / 1024);
    ESP_LOGI(TAG, "The partition size is %ld KB", assets->partition_->size / 1024);
    if (storage_size < assets->partition_->size) {
        ESP_LOGE(TAG, "The free size %ld KB is less than assets partition required %ld KB", storage_size / 1024, assets->partition_->size / 1024);
        return false;
    }

    esp_err_t err = esp_partition_mmap(assets->partition_, 0, assets->partition_->size, ESP_PARTITION_MMAP_DATA, (const void**)&mmap_root_, &mmap_handle_);
    if (err != ESP_OK) {
        ESP_LOGE(TAG, "Failed to mmap assets partition: %s", esp_err_to_name(err));
        return false;
    }

    assets->partition_valid_ = true;

    uint32_t stored_files = *(uint32_t*)(mmap_root_ + 0);
    uint32_t stored_chksum = *(uint32_t*)(mmap_root_ + 4);
    uint32_t stored_len = *(uint32_t*)(mmap_root_ + 8);

    if (stored_len > assets->partition_->size - 12) {
        ESP_LOGD(TAG, "The stored_len (0x%lx) is greater than the partition size (0x%lx) - 12", stored_len, assets->partition_->size);
        return false;
    }

    auto start_time = esp_timer_get_time();
    uint32_t calculated_checksum = CalculateChecksum(mmap_root_ + 12, stored_len);
    auto end_time = esp_timer_get_time();
    ESP_LOGI(TAG, "The checksum calculation time is %d ms", int((end_time - start_time) / 1000));

    if (calculated_checksum != stored_chksum) {
        ESP_LOGE(TAG, "The calculated checksum (0x%lx) does not match the stored checksum (0x%lx)", calculated_checksum, stored_chksum);
        return false;
    }

    checksum_valid_ = true;

    for (uint32_t i = 0; i < stored_files; i++) {
        auto item = (const mmap_assets_table*)(mmap_root_ + 12 + i * sizeof(mmap_assets_table));
        auto asset = Asset{
            .size = static_cast<size_t>(item->asset_size),
            .offset = static_cast<size_t>(12 + sizeof(mmap_assets_table) * stored_files + item->asset_offset)
        };
        assets_[item->asset_name] = asset;
    }
    return checksum_valid_;
}

void Assets::LvglStrategy::UnApplyPartition(Assets* assets) {
    if (mmap_handle_ != 0) {
        esp_partition_munmap(mmap_handle_);
        mmap_handle_ = 0;
        mmap_root_ = nullptr;
    }
    checksum_valid_ = false;
    assets_.clear();
    (void)assets; // Unused parameter
}

bool Assets::LvglStrategy::GetAssetData(Assets* assets, const std::string& name, void*& ptr, size_t& size) {
    auto asset = assets_.find(name);
    if (asset == assets_.end()) {
        return false;
    }
    auto data = (const char*)(mmap_root_ + asset->second.offset);
    if (data[0] != 'Z' || data[1] != 'Z') {
        ESP_LOGE(TAG, "The asset %s is not valid with magic %02x%02x", name.c_str(), data[0], data[1]);
        return false;
    }

    ptr = static_cast<void*>(const_cast<char*>(data + 2));
    size = asset->second.size;
    return true;
}

bool Assets::LvglStrategy::Apply(Assets* assets, bool refresh_display_theme) {
    void* ptr = nullptr;
    size_t size = 0;
    if (!assets->GetAssetData("index.json", ptr, size)) {
        ESP_LOGE(TAG, "The index.json file is not found");
        return false;
    }

    cJSON* root = cJSON_ParseWithLength(static_cast<char*>(ptr), size);
    if (root == nullptr) {
        ESP_LOGE(TAG, "The index.json file is not valid");
        return false;
    }

    cJSON* version = cJSON_GetObjectItem(root, "version");
    if (cJSON_IsNumber(version)) {
        if (version->valuedouble > 1) {
            ESP_LOGE(TAG, "The assets version %d is not supported, please upgrade the firmware", version->valueint);
            return false;
        }
    }

    Assets::LoadSrmodelsFromIndex(assets, root);

    auto& theme_manager = LvglThemeManager::GetInstance();
    auto light_theme = theme_manager.GetTheme("light");
    auto dark_theme = theme_manager.GetTheme("dark");

    cJSON* font = cJSON_GetObjectItem(root, "text_font");
    if (cJSON_IsString(font)) {
        std::string fonts_text_file = font->valuestring;
        if (assets->GetAssetData(fonts_text_file, ptr, size)) {
            auto text_font = std::make_shared<LvglCBinFont>(ptr);
            if (text_font->font() == nullptr) {
                ESP_LOGE(TAG, "Failed to load fonts.bin");
                return false;
            }
            if (light_theme != nullptr) {
                light_theme->set_text_font(text_font);
            }
            if (dark_theme != nullptr) {
                dark_theme->set_text_font(text_font);
            }
        } else {
            ESP_LOGE(TAG, "The font file %s is not found", fonts_text_file.c_str());
        }
    }

    cJSON* emoji_collection = cJSON_GetObjectItem(root, "emoji_collection");
    if (cJSON_IsArray(emoji_collection)) {
        auto custom_emoji_collection = std::make_shared<EmojiCollection>();
        int emoji_count = cJSON_GetArraySize(emoji_collection);
        for (int i = 0; i < emoji_count; i++) {
            cJSON* emoji = cJSON_GetArrayItem(emoji_collection, i);
            if (cJSON_IsObject(emoji)) {
                cJSON* name = cJSON_GetObjectItem(emoji, "name");
                cJSON* file = cJSON_GetObjectItem(emoji, "file");
                cJSON* eaf = cJSON_GetObjectItem(emoji, "eaf");
                if (cJSON_IsString(name) && cJSON_IsString(file) && (NULL== eaf)) {
                    if (!assets->GetAssetData(file->valuestring, ptr, size)) {
                        ESP_LOGE(TAG, "Emoji %s image file %s is not found", name->valuestring, file->valuestring);
                        continue;
                    }
                    custom_emoji_collection->AddEmoji(name->valuestring, new LvglRawImage(ptr, size));
                }
            }
        }
        if (light_theme != nullptr) {
            light_theme->set_emoji_collection(custom_emoji_collection);
        }
        if (dark_theme != nullptr) {
            dark_theme->set_emoji_collection(custom_emoji_collection);
        }
    }

    cJSON* skin = cJSON_GetObjectItem(root, "skin");
    if (cJSON_IsObject(skin)) {
        cJSON* light_skin = cJSON_GetObjectItem(skin, "light");
        if (cJSON_IsObject(light_skin) && light_theme != nullptr) {
            cJSON* text_color = cJSON_GetObjectItem(light_skin, "text_color");
            cJSON* background_color = cJSON_GetObjectItem(light_skin, "background_color");
            cJSON* background_image = cJSON_GetObjectItem(light_skin, "background_image");
            if (cJSON_IsString(text_color)) {
                light_theme->set_text_color(LvglTheme::ParseColor(text_color->valuestring));
            }
            if (cJSON_IsString(background_color)) {
                light_theme->set_background_color(LvglTheme::ParseColor(background_color->valuestring));
                light_theme->set_chat_background_color(LvglTheme::ParseColor(background_color->valuestring));
            }
            if (cJSON_IsString(background_image)) {
                if (!assets->GetAssetData(background_image->valuestring, ptr, size)) {
                    ESP_LOGE(TAG, "The background image file %s is not found", background_image->valuestring);
                    return false;
                }
                auto background_image = std::make_shared<LvglCBinImage>(ptr);
                light_theme->set_background_image(background_image);
            }
        }
        cJSON* dark_skin = cJSON_GetObjectItem(skin, "dark");
        if (cJSON_IsObject(dark_skin) && dark_theme != nullptr) {
            cJSON* text_color = cJSON_GetObjectItem(dark_skin, "text_color");
            cJSON* background_color = cJSON_GetObjectItem(dark_skin, "background_color");
            cJSON* background_image = cJSON_GetObjectItem(dark_skin, "background_image");
            if (cJSON_IsString(text_color)) {
                dark_theme->set_text_color(LvglTheme::ParseColor(text_color->valuestring));
            }
            if (cJSON_IsString(background_color)) {
                dark_theme->set_background_color(LvglTheme::ParseColor(background_color->valuestring));
                dark_theme->set_chat_background_color(LvglTheme::ParseColor(background_color->valuestring));
            }
            if (cJSON_IsString(background_image)) {
                if (!assets->GetAssetData(background_image->valuestring, ptr, size)) {
                    ESP_LOGE(TAG, "The background image file %s is not found", background_image->valuestring);
                    return false;
                }
                auto background_image = std::make_shared<LvglCBinImage>(ptr);
                dark_theme->set_background_image(background_image);
            }
        }
    }

    if (refresh_display_theme) {
        auto display = Board::GetInstance().GetDisplay();
        ESP_LOGI(TAG, "Refreshing display theme...");

        auto current_theme = display->GetTheme();
        if (current_theme != nullptr) {
            display->SetTheme(current_theme);
        }

        // Parse hide_subtitle configuration
        cJSON* hide_subtitle = cJSON_GetObjectItem(root, "hide_subtitle");
        if (cJSON_IsBool(hide_subtitle)) {
            bool hide = cJSON_IsTrue(hide_subtitle);
            auto lcd_display = dynamic_cast<LcdDisplay*>(display);
            if (lcd_display != nullptr) {
                lcd_display->SetHideSubtitle(hide);
                ESP_LOGI(TAG, "Set hide_subtitle to %s", hide ? "true" : "false");
            }
        }
    }
    
    cJSON_Delete(root);
    return true;
}
#endif // HAVE_LVGL

bool Assets::EmoteStrategy::InitializePartition(Assets* assets) {
    assets->partition_valid_ = false;

    if (!Assets::FindPartition(assets)) {
        return false;
    }

    esp_err_t ret = ESP_ERR_INVALID_STATE;
    auto display = Board::GetInstance().GetDisplay();
    auto* emote_display = dynamic_cast<emote::EmoteDisplay*>(display);
    if (emote_display && emote_display->GetEmoteHandle() != nullptr) {
        const emote_data_t data = {
            .type = EMOTE_SOURCE_PARTITION,
            .source = {
                .partition_label = PARTITION_LABEL,
            },
            .flags = {
                .mmap_enable = true, //must be true here!!!
            },
        };
        ret = emote_mount_assets(emote_display->GetEmoteHandle(), &data);
    } else {
        ESP_LOGE(TAG, "Emote display is not initialized");
    }
    assets->partition_valid_ = ((ret == ESP_OK) ? true : false);
    return assets->partition_valid_;
}

void Assets::EmoteStrategy::UnApplyPartition(Assets* assets) {
    auto display = Board::GetInstance().GetDisplay();
    auto* emote_display = dynamic_cast<emote::EmoteDisplay*>(display);
    if (emote_display && emote_display->GetEmoteHandle() != nullptr) {
        emote_unmount_assets(emote_display->GetEmoteHandle());
    }
    (void)assets; // Unused parameter
}

bool Assets::EmoteStrategy::GetAssetData(Assets* assets, const std::string& name, void*& ptr, size_t& size) {
    auto display = Board::GetInstance().GetDisplay();
    auto* emote_display = dynamic_cast<emote::EmoteDisplay*>(display);
    if (emote_display && emote_display->GetEmoteHandle() != nullptr) {
        const uint8_t* data = nullptr;
        size_t data_size = 0;
        if (ESP_OK == emote_get_asset_data_by_name(emote_display->GetEmoteHandle(), name.c_str(), &data, &data_size)) {
            ptr = const_cast<void*>(static_cast<const void*>(data));
            size = data_size;
            return true;
        }
        ESP_LOGE(TAG, "Failed to get asset data by name: %s", name.c_str());
        return false;
    }
    (void)assets; // Unused parameter
    return false;
}

bool Assets::EmoteStrategy::Apply(Assets* assets, bool refresh_display_theme) {
    Assets::LoadSrmodelsFromIndex(assets);

    auto display = Board::GetInstance().GetDisplay();
    auto* emote_display = dynamic_cast<emote::EmoteDisplay*>(display);

    if (emote_display && emote_display->GetEmoteHandle() != nullptr) {
        emote_load_assets(emote_display->GetEmoteHandle());
    }
    return true;
}

namespace {

std::string BytesToHex(const uint8_t* data, size_t len) {
    static const char kHexDigits[] = "0123456789abcdef";
    std::string out;
    out.reserve(len * 2);
    for (size_t i = 0; i < len; i++) {
        out.push_back(kHexDigits[(data[i] >> 4) & 0x0F]);
        out.push_back(kHexDigits[data[i] & 0x0F]);
    }
    return out;
}

int HexNibble(char c) {
    if (c >= '0' && c <= '9') return c - '0';
    if (c >= 'a' && c <= 'f') return c - 'a' + 10;
    if (c >= 'A' && c <= 'F') return c - 'A' + 10;
    return -1;
}

bool HexToBytes(const std::string& hex, uint8_t* out, size_t expected_len) {
    if (hex.size() != expected_len * 2) {
        return false;
    }
    for (size_t i = 0; i < expected_len; i++) {
        int hi = HexNibble(hex[i * 2]);
        int lo = HexNibble(hex[i * 2 + 1]);
        if (hi < 0 || lo < 0) {
            return false;
        }
        out[i] = static_cast<uint8_t>((hi << 4) | lo);
    }
    return true;
}

void ClearResumeState() {
    Settings settings("assets", true);
    settings.EraseKey("resume_url");
    settings.EraseKey("resume_offset");
    settings.EraseKey("resume_total");
    settings.EraseKey("resume_hdr");
}

void SaveResumeState(const std::string& url, size_t offset, size_t total, const uint8_t* hdr, size_t hdr_len) {
    Settings settings("assets", true);
    settings.SetString("resume_url", url);
    settings.SetInt("resume_offset", static_cast<int32_t>(offset));
    settings.SetInt("resume_total", static_cast<int32_t>(total));
    settings.SetString("resume_hdr", BytesToHex(hdr, hdr_len));
}

}  // namespace

bool Assets::Download(std::string url, std::function<void(int progress, size_t speed)> progress_callback) {
    ESP_LOGI(TAG, "Downloading new version of assets from %s", url.c_str());

    if (partition_ == nullptr && !FindPartition(this)) {
        ESP_LOGE(TAG, "Assets partition not available");
        return false;
    }

    constexpr size_t HEADER_SIZE = 12;
    constexpr size_t CHECKPOINT_INTERVAL = 65536;  // 64 KiB (multiple of 4 KiB flash sector)
    constexpr int MAX_RETRIES = 8;
    constexpr int RETRY_DELAY_MS = 1500;

    const size_t SECTOR_SIZE = esp_partition_get_main_flash_sector_size();
    using BufferPtr = std::unique_ptr<char, decltype(&heap_caps_free)>;

    BufferPtr buffer(
        static_cast<char *>(heap_caps_malloc(SECTOR_SIZE, MALLOC_CAP_INTERNAL)),
        &heap_caps_free);

    if (!buffer) {
        ESP_LOGE(TAG, "Failed to allocate buffer");
        return false;
    }

    size_t content_length = 0;
    size_t total_written = 0;
    size_t current_sector = 0;
    size_t last_checkpoint = 0;
    uint8_t header_buf[HEADER_SIZE] = {0};
    size_t header_collected = 0;

    // Restore sector-aligned checkpoint from NVS if resuming the same URL across a reboot
    {
        Settings settings("assets", false);
        std::string saved_url = settings.GetString("resume_url");
        int32_t saved_offset = settings.GetInt("resume_offset", 0);
        int32_t saved_total = settings.GetInt("resume_total", 0);
        std::string saved_hdr = settings.GetString("resume_hdr");
        uint8_t saved_hdr_bytes[HEADER_SIZE] = {0};

        if (saved_url == url &&
            saved_offset >= static_cast<int32_t>(SECTOR_SIZE) &&
            saved_total >= static_cast<int32_t>(HEADER_SIZE) &&
            saved_total <= static_cast<int32_t>(partition_->size) &&
            saved_offset < saved_total &&
            (static_cast<size_t>(saved_offset) % SECTOR_SIZE) == 0 &&
            HexToBytes(saved_hdr, saved_hdr_bytes, HEADER_SIZE)) {
            memcpy(header_buf, saved_hdr_bytes, HEADER_SIZE);
            header_collected = HEADER_SIZE;
            total_written = static_cast<size_t>(saved_offset) - HEADER_SIZE;
            content_length = static_cast<size_t>(saved_total);
            current_sector = static_cast<size_t>(saved_offset) / SECTOR_SIZE;
            last_checkpoint = static_cast<size_t>(saved_offset);
            ESP_LOGI(TAG, "Resuming assets download from NVS checkpoint: %u / %u bytes (sector %u)",
                     (unsigned int)saved_offset, (unsigned int)content_length, (unsigned int)current_sector);
        }
    }

    // Unapply the partition before writing
    UnApplyPartition();

    auto network = Board::GetInstance().GetNetwork();
    bool success = false;

    for (int attempt = 0; attempt < MAX_RETRIES; attempt++) {
        if (attempt > 0) {
            ESP_LOGW(TAG, "Retrying assets download (%d/%d) from offset %u...",
                     attempt + 1, MAX_RETRIES, (unsigned int)(header_collected + total_written));
            vTaskDelay(pdMS_TO_TICKS(RETRY_DELAY_MS));
        }

        size_t offset = header_collected + total_written;
        auto http = network->CreateHttp(0);
        if (offset > 0) {
            http->SetHeader("Range", "bytes=" + std::to_string(offset) + "-");
        }

        if (!http->Open("GET", url)) {
            ESP_LOGW(TAG, "Failed to open HTTP connection (attempt %d/%d)", attempt + 1, MAX_RETRIES);
            continue;
        }

        int status_code = http->GetStatusCode();
        if (offset > 0 && status_code == 206) {
            size_t remaining = http->GetBodyLength();
            if (remaining == 0) {
                ESP_LOGW(TAG, "HTTP 206 returned zero body length");
                http->Close();
                continue;
            }
            size_t expected_total = offset + remaining;
            if (content_length != 0 && expected_total != content_length) {
                ESP_LOGW(TAG, "Remote assets size changed (%u -> %u), restarting from 0",
                         (unsigned int)content_length, (unsigned int)expected_total);
                header_collected = 0;
                total_written = 0;
                current_sector = 0;
                last_checkpoint = 0;
                content_length = 0;
                ClearResumeState();
                http->Close();
                continue;
            }
            content_length = expected_total;
        } else if (status_code == 200) {
            if (offset > 0) {
                ESP_LOGW(TAG, "Server returned 200 instead of 206 for Range request; restarting from 0");
                header_collected = 0;
                total_written = 0;
                current_sector = 0;
                last_checkpoint = 0;
                ClearResumeState();
            }
            content_length = http->GetBodyLength();
        } else if (status_code == 416) {
            ESP_LOGW(TAG, "HTTP 416 Range Not Satisfiable at offset %u; restarting from 0",
                     (unsigned int)offset);
            header_collected = 0;
            total_written = 0;
            current_sector = 0;
            last_checkpoint = 0;
            content_length = 0;
            ClearResumeState();
            http->Close();
            continue;
        } else if (status_code == 403 || status_code == 404) {
            ESP_LOGE(TAG, "Assets URL returned permanent error status code: %d", status_code);
            http->Close();
            return false;
        } else {
            ESP_LOGW(TAG, "Unexpected HTTP status code %d (attempt %d/%d)",
                     status_code, attempt + 1, MAX_RETRIES);
            http->Close();
            continue;
        }

        if (content_length < HEADER_SIZE) {
            ESP_LOGE(TAG, "Invalid assets content length (%u)", (unsigned int)content_length);
            http->Close();
            return false;
        }

        if (content_length > partition_->size) {
            ESP_LOGE(TAG, "Assets file size (%u) is larger than partition size (%lu)",
                     (unsigned int)content_length, partition_->size);
            http->Close();
            return false;
        }

        if (attempt == 0) {
            size_t sectors_to_erase = (content_length + SECTOR_SIZE - 1) / SECTOR_SIZE;
            ESP_LOGI(TAG,
                     "Sector size: %u, content length: %u, start offset: %u, total sectors: %u",
                     (unsigned int)SECTOR_SIZE, (unsigned int)content_length,
                     (unsigned int)(header_collected + total_written), (unsigned int)sectors_to_erase);
        }

        size_t recent_written = 0;
        int64_t last_calc_time = esp_timer_get_time();
        bool flash_error = false;

        while (true) {
            int ret = http->Read(buffer.get(), SECTOR_SIZE);
            if (ret < 0) {
                ESP_LOGW(TAG, "HTTP read interrupted at offset %u: %s",
                         (unsigned int)(header_collected + total_written), esp_err_to_name(ret));
                break;
            }

            if (ret == 0) {
                break;
            }

            size_t current_offset = header_collected + total_written;
            if (current_offset >= content_length) {
                break;
            }
            size_t chunk_len = std::min(static_cast<size_t>(ret), content_length - current_offset);
            size_t buf_pos = 0;

            // Collect 12-byte assets header in RAM; written to offset 0 only after full payload finishes
            if (header_collected < HEADER_SIZE) {
                size_t need = HEADER_SIZE - header_collected;
                size_t take = std::min(chunk_len, need);
                memcpy(header_buf + header_collected, buffer.get(), take);
                header_collected += take;
                buf_pos += take;
            }

            // Write payload
            if (chunk_len > buf_pos) {
                size_t write_len = chunk_len - buf_pos;
                size_t write_end_offset = HEADER_SIZE + total_written + write_len;
                size_t needed_sectors = (write_end_offset + SECTOR_SIZE - 1) / SECTOR_SIZE;

                while (current_sector < needed_sectors) {
                    size_t sector_start = current_sector * SECTOR_SIZE;
                    size_t sector_end = sector_start + SECTOR_SIZE;
                    if (sector_end > partition_->size) {
                        ESP_LOGE(TAG, "Sector end (%u) exceeds partition size (%lu)",
                                 (unsigned int)sector_end, partition_->size);
                        flash_error = true;
                        break;
                    }
                    esp_err_t err = esp_partition_erase_range(partition_, sector_start, SECTOR_SIZE);
                    if (err != ESP_OK) {
                        ESP_LOGE(TAG, "Failed to erase sector %u at offset %u: %s",
                                 (unsigned int)current_sector, (unsigned int)sector_start, esp_err_to_name(err));
                        flash_error = true;
                        break;
                    }
                    current_sector++;
                }

                if (flash_error) {
                    break;
                }

                esp_err_t err = esp_partition_write(partition_, HEADER_SIZE + total_written,
                                                    buffer.get() + buf_pos, write_len);
                if (err != ESP_OK) {
                    ESP_LOGE(TAG, "Failed to write to assets partition at offset %u: %s",
                             (unsigned int)(HEADER_SIZE + total_written), esp_err_to_name(err));
                    flash_error = true;
                    break;
                }

                total_written += write_len;
                recent_written += write_len;
            }

            // Save sector-aligned checkpoint to NVS every 64 KiB so reboots resume cleanly
            size_t new_offset = header_collected + total_written;
            if (header_collected == HEADER_SIZE && new_offset < content_length) {
                size_t aligned_cp = (new_offset / CHECKPOINT_INTERVAL) * CHECKPOINT_INTERVAL;
                if (aligned_cp >= SECTOR_SIZE && aligned_cp > last_checkpoint) {
                    SaveResumeState(url, aligned_cp, content_length, header_buf, HEADER_SIZE);
                    last_checkpoint = aligned_cp;
                }
            }

            // Calculate progress
            if (esp_timer_get_time() - last_calc_time >= 1000000 || new_offset == content_length) {
                size_t progress = new_offset * 100 / content_length;
                size_t speed = recent_written;
                ESP_LOGI(TAG, "Progress: %u%% (%u/%u), Speed: %u B/s, Sectors erased: %u",
                         (unsigned int)progress,
                         (unsigned int)new_offset,
                         (unsigned int)content_length,
                         (unsigned int)speed,
                         (unsigned int)current_sector);

                if (progress_callback) {
                    progress_callback(progress, speed);
                }
                last_calc_time = esp_timer_get_time();
                recent_written = 0;
            }
        }

        http->Close();

        if (flash_error) {
            ESP_LOGE(TAG, "Assets download aborted due to flash error");
            return false;
        }

        if (header_collected + total_written == content_length) {
            success = true;
            break;
        }

        ESP_LOGW(TAG, "Assets download incomplete (%u/%u bytes), will retry via HTTP Range",
                 (unsigned int)(header_collected + total_written), (unsigned int)content_length);
    }

    // Write header only after all payload bytes are complete
    if (success) {
        esp_err_t err = esp_partition_write(partition_, 0, header_buf, HEADER_SIZE);
        if (err != ESP_OK) {
            ESP_LOGE(TAG, "Failed to write assets header to partition: %s", esp_err_to_name(err));
            success = false;
        }
    }

    if (!success) {
        ESP_LOGE(TAG, "Assets download failed after %d attempts (NVS checkpoint at %u preserved)",
                 MAX_RETRIES, (unsigned int)last_checkpoint);
        return false;
    }

    ClearResumeState();
    ESP_LOGI(TAG, "Header written, assets download completed, total written: %u bytes, total sectors erased: %u",
             (unsigned int)(header_collected + total_written), (unsigned int)current_sector);

    // Re-initialize the assets partition (validates full checksum)
    if (!InitializePartition()) {
        ESP_LOGE(TAG, "Failed to re-initialize assets partition (checksum mismatch?)");
        return false;
    }

    return true;
}