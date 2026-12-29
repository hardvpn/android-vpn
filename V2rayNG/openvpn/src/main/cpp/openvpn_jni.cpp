// JNI boundary between the OpenVPN 3 core and com.hardvpn.openvpn.OpenVpnClient.
//
// The core calls back on the thread that runs connect(), which is a Java thread, so callbacks
// can use its JNIEnv directly. Core log lines are dropped: they contain addresses.

#include <jni.h>

#include <arpa/inet.h>

#include <algorithm>
#include <atomic>
#include <memory>
#include <mutex>
#include <string>
#include <utility>
#include <vector>

// The core as one unit with this file: the tunnel below uses its internal headers, which have to
// see the same settings everywhere.
#include <ovpncli.cpp>
#include <openvpn/tun/builder/client.hpp>

#include "address_map.hpp"
#include "dns_question.hpp"

namespace {

using namespace openvpn;

JavaVM *g_vm = nullptr;

struct Methods
{
    jmethodID event;
    jmethodID protect;
    jmethodID tunNew;
    jmethodID tunAddress;
    jmethodID tunRoute;
    jmethodID tunExcludeRoute;
    jmethodID tunDns;
    jmethodID tunSearchDomain;
    jmethodID tunMtu;
    jmethodID tunEstablish;
} g_methods;

std::string to_string(JNIEnv *env, jbyteArray bytes)
{
    if (!bytes)
        return {};
    std::string out(static_cast<size_t>(env->GetArrayLength(bytes)), '\0');
    env->GetByteArrayRegion(bytes, 0, static_cast<jsize>(out.size()), reinterpret_cast<jbyte *>(out.data()));
    return out;
}

class MappedTun;

// Lets other threads ask the running tunnel whether its server still forwards traffic.
struct Question
{
    std::mutex lock;
    // Null while there is no tunnel. Set only on the thread that moves the packets.
    MappedTun *tun = nullptr;
    std::atomic<jlong> answers{0};
};

// The core's own tunnel, with the packets passed through an AddressMap.
class MappedTun : public TunClient, private TunClientParent
{
  public:
    MappedTun(openvpn_io::io_context &io_context, TunClientFactory &factory, TunClientParent &parent, TransportClient *transport, hardvpn::AddressMap &map, Frame::Ptr frame, std::shared_ptr<Question> question)
        : io_context_(io_context), parent_(parent), map_(map), tun_(factory.new_tun_client_obj(io_context, *this, transport)),
          frame_(std::move(frame)), question_(std::move(question))
    {
        const std::lock_guard<std::mutex> guard(question_->lock);
        question_->tun = this;
    }

    ~MappedTun() override
    {
        withdraw();
    }

    // From any thread: sends DNS questions through the server, whose answers are counted.
    static void ask(const std::shared_ptr<Question> &question)
    {
        const std::lock_guard<std::mutex> guard(question->lock);
        if (!question->tun)
            return;
        openvpn_io::post(question->tun->io_context_, [question]
                         {
            // Only this thread changes it, so it stays valid here without the lock.
            if (question->tun)
                question->tun->send_questions(); });
    }

    void tun_start(const OptionList &options, TransportClient &transport, CryptoDCSettings &crypto) override
    {
        tun_->tun_start(options, transport, crypto);
    }

    void stop() override
    {
        withdraw();
        tun_->stop();
    }

    void set_disconnect() override
    {
        tun_->set_disconnect();
    }

    bool tun_send(BufferAllocated &packet) override
    {
        if (hardvpn::is_dns_answer(packet.c_data(), packet.size()))
        {
            question_->answers++;
            return true;
        }
        map_.inbound(packet.data(), packet.size());
        return tun_->tun_send(packet);
    }

    std::string tun_name() const override
    {
        return tun_->tun_name();
    }

    std::string vpn_ip4() const override
    {
        return tun_->vpn_ip4();
    }

    std::string vpn_ip6() const override
    {
        return tun_->vpn_ip6();
    }

    std::string vpn_gw4() const override
    {
        return tun_->vpn_gw4();
    }

    std::string vpn_gw6() const override
    {
        return tun_->vpn_gw6();
    }

    int vpn_mtu() const override
    {
        return tun_->vpn_mtu();
    }

    void apply_push_update(const OptionList &options, TransportClient &transport) override
    {
        tun_->apply_push_update(options, transport);
        // The inner tunnel restarts in a posted task and then calls this object.
        openvpn_io::post(io_context_, [self = RCPtr<MappedTun>(this)] {});
    }

  private:
    void withdraw()
    {
        const std::lock_guard<std::mutex> guard(question_->lock);
        if (question_->tun == this)
            question_->tun = nullptr;
    }

    // This app is outside its own VPN, so it cannot simply open a connection through the server.
    void send_questions()
    {
        in_addr source{};
        if (inet_pton(AF_INET, tun_->vpn_ip4().c_str(), &source) != 1)
            return;
        // Two public resolvers, as one alone may be blocked where the server is.
        for (const char *resolver : {"1.1.1.1", "8.8.8.8"})
        {
            in_addr target{};
            inet_pton(AF_INET, resolver, &target);
            const auto question = hardvpn::dns_question(source.s_addr, target.s_addr);
            BufferAllocated packet;
            frame_->prepare(Frame::READ_TUN, packet);
            packet.write(question.data(), question.size());
            parent_.tun_recv(packet);
        }
    }

    void tun_recv(BufferAllocated &packet) override
    {
        map_.outbound(packet.data(), packet.size());
        parent_.tun_recv(packet);
    }

    void tun_error(const Error::Type error, const std::string &text) override
    {
        parent_.tun_error(error, text);
    }

    void tun_pre_tun_config() override
    {
        parent_.tun_pre_tun_config();
    }

    void tun_pre_route_config() override
    {
        parent_.tun_pre_route_config();
    }

    void tun_connected() override
    {
        parent_.tun_connected();
    }

    void tun_event(ClientEvent::Base::Ptr event) override
    {
        parent_.tun_event(std::move(event));
    }

    openvpn_io::io_context &io_context_;
    TunClientParent &parent_;
    hardvpn::AddressMap &map_;
    TunClient::Ptr tun_;
    Frame::Ptr frame_;
    std::shared_ptr<Question> question_;
};

class MappedTunFactory : public TunClientFactory
{
  public:
    MappedTunFactory(TunClientFactory::Ptr factory, hardvpn::AddressMap &map, Frame::Ptr frame, std::shared_ptr<Question> question)
        : factory_(std::move(factory)), map_(map), frame_(std::move(frame)), question_(std::move(question))
    {
    }

    TunClient::Ptr new_tun_client_obj(openvpn_io::io_context &io_context, TunClientParent &parent, TransportClient *transport) override
    {
        return new MappedTun(io_context, *factory_, parent, transport, map_, frame_, question_);
    }

    bool layer_2_supported() const override
    {
        return factory_->layer_2_supported();
    }

    bool supports_epoch_data() override
    {
        return factory_->supports_epoch_data();
    }

    void finalize(const bool disconnected) override
    {
        factory_->finalize(disconnected);
    }

  private:
    TunClientFactory::Ptr factory_;
    hardvpn::AddressMap &map_;
    Frame::Ptr frame_;
    std::shared_ptr<Question> question_;
};

class Client : public ClientAPI::OpenVPNClient
{
  public:
    Client(JNIEnv *env, jobject callback)
        : callback_(env->NewGlobalRef(callback))
    {
    }

    ~Client() override
    {
        if (JNIEnv *e = env())
            e->DeleteGlobalRef(callback_);
    }

    // Same settings as the core's own Android tunnel, see ClientOptions in cliopt.hpp.
    TunClientFactory *new_tun_factory(const ExternalTun::Config &config, const OptionList &) override
    {
        const TunBuilderClient::ClientConfig::Ptr tun = TunBuilderClient::ClientConfig::new_obj();
        tun->builder = this;
        tun->tun_prop = config.tun_prop;
        tun->frame = config.frame;
        tun->stats = config.stats;
        tun->eer_factory.reset(new EmulateExcludeRouteFactoryImpl(false));
        if (config.tun_persist)
            tun->tun_persist.reset(new TunBuilderClient::TunPersist(true, TunWrapObjRetain::NO_RETAIN, this));
        return new MappedTunFactory(tun, address_map_, config.frame, question_);
    }

    jlong answers(bool ask)
    {
        if (ask)
            MappedTun::ask(question_);
        return question_->answers;
    }

    // Called from tun_builder_establish, so on the thread that also moves the packets.
    hardvpn::AddressMap &address_map()
    {
        return address_map_;
    }

    // The core refers to these from its own thread only while connect() runs.
    bool socket_protect(openvpn_io::detail::socket_type socket, std::string, bool) override
    {
        return call(g_methods.protect, static_cast<jint>(socket));
    }

    bool tun_builder_new() override
    {
        return call(g_methods.tunNew);
    }

    bool tun_builder_set_remote_address(const std::string &, bool) override
    {
        return true;
    }

    bool tun_builder_add_address(const std::string &address, int prefix, const std::string &, bool, bool) override
    {
        return call_text(g_methods.tunAddress, address, prefix);
    }

    // With route emulation the core turns exclusions into plain routes before calling us.
    bool tun_builder_reroute_gw(bool ipv4, bool ipv6, unsigned int) override
    {
        return (!ipv4 || call_text(g_methods.tunRoute, "0.0.0.0", 0))
               && (!ipv6 || call_text(g_methods.tunRoute, "::", 0));
    }

    bool tun_builder_add_route(const std::string &address, int prefix, int, bool) override
    {
        return call_text(g_methods.tunRoute, address, prefix);
    }

    bool tun_builder_exclude_route(const std::string &address, int prefix, int, bool) override
    {
        return call_text(g_methods.tunExcludeRoute, address, prefix);
    }

    bool tun_builder_set_dns_options(const DnsOptions &dns) override
    {
        for (const auto &server : dns.servers)
        {
            for (const auto &address : server.second.addresses)
            {
                if (!call_text(g_methods.tunDns, address.address, 0))
                    return false;
            }
        }
        for (const auto &domain : dns.search_domains)
        {
            if (!call_text(g_methods.tunSearchDomain, domain.domain, 0))
                return false;
        }
        return true;
    }

    bool tun_builder_set_mtu(int mtu) override
    {
        return call(g_methods.tunMtu, static_cast<jint>(mtu));
    }

    bool tun_builder_set_session_name(const std::string &) override
    {
        return true;
    }

    int tun_builder_establish() override
    {
        JNIEnv *e = env();
        const jint fd = e->CallIntMethod(callback_, g_methods.tunEstablish);
        return cleared(e) ? fd : -1;
    }

    bool pause_on_connection_timeout() override
    {
        return false;
    }

    void event(const ClientAPI::Event &event) override
    {
        JNIEnv *e = env();
        // Only the fixed event name crosses the boundary; event.info can hold addresses.
        jstring name = e->NewStringUTF(event.name.c_str());
        e->CallVoidMethod(callback_, g_methods.event, name, static_cast<jboolean>(event.fatal));
        cleared(e);
        e->DeleteLocalRef(name);
    }

    void acc_event(const ClientAPI::AppCustomControlMessageEvent &) override
    {
    }
    void log(const ClientAPI::LogInfo &) override
    {
    }
    void external_pki_cert_request(ClientAPI::ExternalPKICertRequest &request) override
    {
        request.error = true;
    }
    void external_pki_sign_request(ClientAPI::ExternalPKISignRequest &request) override
    {
        request.error = true;
    }

  private:
    static JNIEnv *env()
    {
        JNIEnv *e = nullptr;
        g_vm->GetEnv(reinterpret_cast<void **>(&e), JNI_VERSION_1_6);
        return e;
    }

    // A Java exception must not stay pending while the core keeps running.
    static bool cleared(JNIEnv *e)
    {
        if (!e->ExceptionCheck())
            return true;
        e->ExceptionClear();
        return false;
    }

    template <typename... Args>
    bool call(jmethodID method, Args... args)
    {
        JNIEnv *e = env();
        const jboolean result = e->CallBooleanMethod(callback_, method, args...);
        return cleared(e) && result;
    }

    bool call_text(jmethodID method, const std::string &text, int number)
    {
        JNIEnv *e = env();
        // Server-pushed text; anything but printable ASCII is not a valid address or domain.
        for (const char c : text)
        {
            if (c < 0x20 || c > 0x7e)
                return false;
        }
        jstring value = e->NewStringUTF(text.c_str());
        const jboolean result = e->CallBooleanMethod(callback_, method, value, static_cast<jint>(number));
        const bool ok = cleared(e) && result;
        e->DeleteLocalRef(value);
        return ok;
    }

    jobject callback_;
    hardvpn::AddressMap address_map_;
    std::shared_ptr<Question> question_ = std::make_shared<Question>();
};

Client *client(jlong handle)
{
    return reinterpret_cast<Client *>(handle);
}

jlong native_create(JNIEnv *env, jclass, jobject callback)
{
    return reinterpret_cast<jlong>(new Client(env, callback));
}

// Blocks until the session ends. Returns false when it ended with an error.
jboolean native_run(JNIEnv *env, jclass, jlong handle, jbyteArray profile, jbyteArray username, jbyteArray password)
{
    try
    {
        ClientAPI::Config config;
        config.content = to_string(env, profile);
        config.guiVersion = "HardVPN";
        // Keeps the interface, and so the protection, while the core reconnects.
        config.tunPersist = true;
        config.googleDnsFallback = true;
        config.tlsVersionMinOverride = "tls_1_2";
        // Public servers still offer AES-CBC only. Broken ciphers (BF, DES) stay disabled.
        config.enableNonPreferredDCAlgorithms = true;
        // Some of them also push compression. The core unpacks it and never compresses itself,
        // which would let the size of a packet tell something about its contents.
        config.compressionMode = "asym";

        ClientAPI::EvalConfig eval = client(handle)->eval_config(config);
        if (!eval.error && eval.externalPki)
        {
            // No client certificate in the profile: the server authenticates by password only.
            config.disableClientCert = true;
            eval = client(handle)->eval_config(config);
        }
        if (eval.error)
            return JNI_FALSE;
        if (!eval.autologin)
        {
            ClientAPI::ProvideCreds creds;
            creds.username = to_string(env, username);
            creds.password = to_string(env, password);
            if (client(handle)->provide_creds(creds).error)
                return JNI_FALSE;
        }
        return client(handle)->connect().error ? JNI_FALSE : JNI_TRUE;
    }
    catch (const std::exception &)
    {
        return JNI_FALSE;
    }
}

void native_stop(JNIEnv *, jclass, jlong handle)
{
    client(handle)->stop();
}

void native_pause(JNIEnv *, jclass, jlong handle)
{
    client(handle)->pause("no network");
}

void native_resume(JNIEnv *, jclass, jlong handle)
{
    client(handle)->resume();
}

void native_reconnect(JNIEnv *, jclass, jlong handle)
{
    client(handle)->reconnect(0);
}

jlongArray native_traffic(JNIEnv *env, jclass, jlong handle)
{
    const ClientAPI::TransportStats stats = client(handle)->transport_stats();
    const jlong values[] = {stats.bytesIn, stats.bytesOut};
    jlongArray out = env->NewLongArray(2);
    if (out)
        env->SetLongArrayRegion(out, 0, 2, values);
    return out;
}

jlong native_answers(JNIEnv *, jclass, jlong handle, jboolean ask)
{
    return client(handle)->answers(ask);
}

// Pairs of interface and server side: first the address, then DNS servers. Empty: no mapping.
jboolean native_map_addresses(JNIEnv *env, jclass, jlong handle, jobjectArray pairs)
{
    std::vector<hardvpn::AddressMap::Address> parsed;
    for (jsize i = 0; i < env->GetArrayLength(pairs); i++)
    {
        const auto text = static_cast<jstring>(env->GetObjectArrayElement(pairs, i));
        const char *chars = text ? env->GetStringUTFChars(text, nullptr) : nullptr;
        in_addr address{};
        const bool ok = chars && inet_pton(AF_INET, chars, &address) == 1;
        if (chars)
            env->ReleaseStringUTFChars(text, chars);
        env->DeleteLocalRef(text);
        if (!ok)
            return JNI_FALSE;
        parsed.push_back(address.s_addr);
    }
    if (parsed.size() < 2)
    {
        client(handle)->address_map().clear();
        return parsed.empty() ? JNI_TRUE : JNI_FALSE;
    }
    std::vector<std::pair<hardvpn::AddressMap::Address, hardvpn::AddressMap::Address>> dns;
    for (std::size_t i = 2; i + 1 < parsed.size(); i += 2)
        dns.emplace_back(parsed[i], parsed[i + 1]);
    client(handle)->address_map().set(parsed[0], parsed[1], std::move(dns));
    return JNI_TRUE;
}

void native_destroy(JNIEnv *, jclass, jlong handle)
{
    delete client(handle);
}

} // namespace

extern "C" JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM *vm, void *)
{
    g_vm = vm;
    JNIEnv *env = nullptr;
    if (vm->GetEnv(reinterpret_cast<void **>(&env), JNI_VERSION_1_6) != JNI_OK)
        return JNI_ERR;

    jclass callback = env->FindClass("com/hardvpn/openvpn/OpenVpnClient$Callback");
    jclass owner = env->FindClass("com/hardvpn/openvpn/OpenVpnClient");
    if (!callback || !owner)
        return JNI_ERR;

    g_methods = {
        env->GetMethodID(callback, "onEvent", "(Ljava/lang/String;Z)V"),
        env->GetMethodID(callback, "protect", "(I)Z"),
        env->GetMethodID(callback, "tunNew", "()Z"),
        env->GetMethodID(callback, "tunAddress", "(Ljava/lang/String;I)Z"),
        env->GetMethodID(callback, "tunRoute", "(Ljava/lang/String;I)Z"),
        env->GetMethodID(callback, "tunExcludeRoute", "(Ljava/lang/String;I)Z"),
        env->GetMethodID(callback, "tunDns", "(Ljava/lang/String;I)Z"),
        env->GetMethodID(callback, "tunSearchDomain", "(Ljava/lang/String;I)Z"),
        env->GetMethodID(callback, "tunMtu", "(I)Z"),
        env->GetMethodID(callback, "tunEstablish", "()I"),
    };
    if (env->ExceptionCheck())
        return JNI_ERR;

    const JNINativeMethod natives[] = {
        {"nativeCreate", "(Lcom/hardvpn/openvpn/OpenVpnClient$Callback;)J", reinterpret_cast<void *>(native_create)},
        {"nativeRun", "(J[B[B[B)Z", reinterpret_cast<void *>(native_run)},
        {"nativeStop", "(J)V", reinterpret_cast<void *>(native_stop)},
        {"nativePause", "(J)V", reinterpret_cast<void *>(native_pause)},
        {"nativeResume", "(J)V", reinterpret_cast<void *>(native_resume)},
        {"nativeReconnect", "(J)V", reinterpret_cast<void *>(native_reconnect)},
        {"nativeTraffic", "(J)[J", reinterpret_cast<void *>(native_traffic)},
        {"nativeAnswers", "(JZ)J", reinterpret_cast<void *>(native_answers)},
        {"nativeMapAddresses", "(J[Ljava/lang/String;)Z", reinterpret_cast<void *>(native_map_addresses)},
        {"nativeDestroy", "(J)V", reinterpret_cast<void *>(native_destroy)},
    };
    if (env->RegisterNatives(owner, natives, sizeof(natives) / sizeof(natives[0])) != JNI_OK)
        return JNI_ERR;
    return JNI_VERSION_1_6;
}
