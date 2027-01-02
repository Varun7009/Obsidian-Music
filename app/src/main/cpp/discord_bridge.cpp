// Official Discord Social SDK only. All native session operations are serialized by Kotlin.
#define DISCORDPP_IMPLEMENTATION
#include "discordpp.h"
#include <android/log.h>
#include <jni.h>
#include <atomic>
#include <chrono>
#include <cstdint>
#include <memory>
#include <optional>
#include <string>

namespace {
using Clock = std::chrono::steady_clock;
enum Receipt : int {
    Pending = 0, LocalAccepted = 1, LinkedEchoed = 2, LinkedAcceptedNoEcho = 3,
    UpdateRejected = -1, IdentityMismatch = -2
};
constexpr char TAG[] = "ObsidianDiscordSDK";
const char* route(bool linked) { return linked ? "linked" : "local"; }
// Never log SDK message strings (they may include URLs/metadata); only finite state and numeric codes.
void logResult(const char* step, bool linked, discordpp::ClientResult const& result) {
    __android_log_print(result.Successful() ? ANDROID_LOG_INFO : ANDROID_LOG_WARN, TAG,
        "%s route=%s accepted=%d type=%d code=%d http=%d", step, route(linked),
        result.Successful() ? 1 : 0, static_cast<int>(result.Type()),
        result.ErrorCode(), static_cast<int>(result.Status()));
}
struct Session {
    std::shared_ptr<std::atomic<int>> reply;
    bool linked = false;
    uint64_t expectedApp = 0;
    uint64_t expectedAccount = 0;
    bool connecting = false;
    bool verified = false;
    std::shared_ptr<std::atomic<int>> auth = std::make_shared<std::atomic<int>>(0);
    std::optional<discordpp::Activity> pending;
    std::string details;
    std::string state;
    Clock::time_point echoUntil{};
    int reported = Pending;
    discordpp::Client client;
    void submit(discordpp::Activity a) {
        auto done = reply;
        auto viaLinked = linked;
        client.UpdateRichPresence(std::move(a), [done, viaLinked](discordpp::ClientResult response) {
            logResult("activity_update", viaLinked, response);
            done->store(response.Successful() ? 1 : UpdateRejected);
        });
    }
    int publishReceipt() {
        if (reported != Pending) return reported;
        if (!reply) return Pending;
        const int ack = reply->load();
        if (ack < 0) return reported = ack;
        if (ack == 0) return Pending;
        if (!linked) return reported = LocalAccepted;
        // This is an SDK self-readback only; not proof of external Discord profile visibility.
        auto me = client.GetCurrentUserV2();
        if (client.GetStatus() == discordpp::Client::Status::Ready && me &&
            me->Id() == expectedAccount && client.GetApplicationId() == expectedApp) {
            auto activity = me->GameActivity();
            if (activity && activity->ApplicationId().value_or(0) == expectedApp &&
                activity->Type() == discordpp::ActivityTypes::Listening &&
                activity->Details().value_or("") == details && activity->State().value_or("") == state) {
                __android_log_print(ANDROID_LOG_INFO, TAG, "linked SDK readback=matching_activity profile_visibility=unverified");
                return reported = LinkedEchoed;
            }
        }
        if (echoUntil == Clock::time_point{}) echoUntil = Clock::now() + std::chrono::seconds(4);
        if (Clock::now() >= echoUntil) {
            __android_log_print(ANDROID_LOG_WARN, TAG, "linked SDK readback=no_matching_activity profile_visibility=unverified");
            return reported = LinkedAcceptedNoEcho;
        }
        return Pending;
    }
};
Session* session(jlong h) { return reinterpret_cast<Session*>(static_cast<intptr_t>(h)); }
std::string utf8(JNIEnv* env, jbyteArray value) {
    if (!value) return {};
    const jsize count = env->GetArrayLength(value);
    std::string out(static_cast<size_t>(count), '\0');
    if (count) env->GetByteArrayRegion(value, 0, count, reinterpret_cast<jbyte*>(out.data()));
    return out;
}
}
#define BRIDGE(name) Java_com_varun_obsidian_core_social_discord_DiscordNative_##name
extern "C" JNIEXPORT jlong JNICALL BRIDGE(create)(JNIEnv* env, jobject, jlong appId, jbyteArray bearer, jlong expectedAccount) {
    if (appId <= 0 || (bearer && expectedAccount == 0)) return 0;
    try {
        auto s = std::make_unique<Session>();
        s->linked = bearer != nullptr;
        s->expectedApp = static_cast<uint64_t>(appId);
        s->expectedAccount = static_cast<uint64_t>(expectedAccount);
        if (s->linked) s->client.SetStatusChangedCallback(
            [weakAuth = std::weak_ptr<std::atomic<int>>(s->auth)](discordpp::Client::Status status, discordpp::Client::Error error, int32_t detail) {
                __android_log_print(ANDROID_LOG_INFO, TAG, "linked connection_status=%d error=%d detail=%d",
                    static_cast<int>(status), static_cast<int>(error), detail);
                if (status == discordpp::Client::Status::Disconnected && error != discordpp::Client::Error::None) {
                    if (auto auth = weakAuth.lock()) {
                        auth->store(-2);
                    }
                }
            });
        if (s->linked) {
            auto token = utf8(env, bearer);
            if (token.empty() || env->ExceptionCheck()) return 0;
            auto auth = s->auth;
            // App-scoped OAuth Bearer, never a raw Discord session token.
            // Connect determines application ID; confirm it and account at Ready.
            s->client.UpdateToken(discordpp::AuthorizationTokenType::Bearer, std::move(token),
                [auth](discordpp::ClientResult result) {
                    logResult("token_update", true, result);
                    auth->store(result.Successful() ? 1 : UpdateRejected);
                });
        } else {
            s->client.SetApplicationId(s->expectedApp);
        }
        return static_cast<jlong>(reinterpret_cast<intptr_t>(s.release()));
    } catch (...) { return 0; }
}
extern "C" JNIEXPORT jboolean JNICALL BRIDGE(update)(JNIEnv* env, jobject, jlong h,
    jbyteArray title, jbyteArray artist, jbyteArray artwork, jbyteArray alt, jlong start,
    jlong end, jbyteArray url) {
    auto* s = session(h);
    if (!s) return JNI_FALSE;
    try {
        auto detail = utf8(env,title), state = utf8(env,artist), image = utf8(env,artwork),
            caption = utf8(env,alt), link = utf8(env,url);
        if (env->ExceptionCheck() || detail.empty()) return JNI_FALSE;
        discordpp::Activity activity;
        activity.SetName("Obsidian Music");
        activity.SetType(discordpp::ActivityTypes::Listening);
        // Show actual song title as Discord status text, not a game masquerade.
        activity.SetStatusDisplayType(discordpp::StatusDisplayTypes::Details);
        activity.SetSupportedPlatforms(static_cast<discordpp::ActivityGamePlatforms>(
            static_cast<int>(discordpp::ActivityGamePlatforms::Desktop) |
            static_cast<int>(discordpp::ActivityGamePlatforms::IOS) |
            static_cast<int>(discordpp::ActivityGamePlatforms::Android)));
        activity.SetDetails(detail);
        if (!state.empty()) activity.SetState(state);
        if (!image.empty()) {
            discordpp::ActivityAssets assets;
            assets.SetLargeImage(image);
            if (!caption.empty()) assets.SetLargeText(caption);
            activity.SetAssets(assets);
        }
        if (start > 0) {
            discordpp::ActivityTimestamps timestamps;
            timestamps.SetStart(static_cast<uint64_t>(start));
            if (end > start) timestamps.SetEnd(static_cast<uint64_t>(end));
            activity.SetTimestamps(timestamps);
        }
        if (!link.empty()) {
            discordpp::ActivityButton button;
            button.SetLabel("Listen on Obsidian");
            button.SetUrl(link);
            activity.AddButton(button);
        }
        s->reply = std::make_shared<std::atomic<int>>(0);
        s->details = detail;
        s->state = state;
        s->echoUntil = {};
        s->reported = Pending;
        if (s->linked) s->pending.emplace(std::move(activity));
        else s->submit(std::move(activity));
        return JNI_TRUE;
    } catch (...) { return JNI_FALSE; }
}
extern "C" JNIEXPORT jint JNICALL BRIDGE(pump)(JNIEnv*, jobject, jlong h) {
    auto* s=session(h);
    if (!s) return UpdateRejected;
    try {
        discordpp::RunCallbacks();
        if (s->linked) {
            const int tokenState = s->auth->load();
            if (tokenState < 0) return UpdateRejected;
            if (tokenState > 0 && !s->connecting && s->pending) {
                s->connecting = true;
                s->client.Connect();
            }
            if (s->pending && s->client.GetStatus() == discordpp::Client::Status::Ready) {
                const uint64_t app = s->client.GetApplicationId();
                auto me = s->client.GetCurrentUserV2();
                if ((app != 0 && app != s->expectedApp) ||
                    (me && me->Id() != 0 && me->Id() != s->expectedAccount)) {
                    __android_log_print(ANDROID_LOG_WARN, TAG, "linked identity_mismatch app_match=%d account_match=%d",
                        app == s->expectedApp, me && me->Id() == s->expectedAccount);
                    s->pending.reset();
                    return s->reported = IdentityMismatch;
                }
                if (app != s->expectedApp || !me || me->Id() != s->expectedAccount) return Pending;
                if (!s->verified) {
                    __android_log_print(ANDROID_LOG_INFO, TAG, "linked SDK Ready app_match=1 account_match=1");
                    s->verified = true;
                }
                s->submit(std::move(*s->pending));
                s->pending.reset();
            }
        }
        return s->publishReceipt();
    } catch (...) { return UpdateRejected; }
}
extern "C" JNIEXPORT void JNICALL BRIDGE(clear)(JNIEnv*, jobject, jlong h) {
    if (auto* s = session(h)) {
        try {
            s->pending.reset();
            s->reply.reset();
            s->details.clear();
            s->state.clear();
            if (!s->linked || (s->verified && s->client.GetStatus() == discordpp::Client::Status::Ready)) {
                s->client.ClearRichPresence();
            }
            discordpp::RunCallbacks();
        } catch (...) {}
    }
}
extern "C" JNIEXPORT void JNICALL BRIDGE(close)(JNIEnv*, jobject, jlong h) {
    if (auto* s = session(h)) {
        if (s->linked && s->connecting) {
            try { s->client.Disconnect(); discordpp::RunCallbacks(); } catch (...) {}
        }
        delete s;
    }
}

