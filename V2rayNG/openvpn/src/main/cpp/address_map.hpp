// Lets one VPN interface outlive the server it was opened for.
//
// Android routes traffic outside the VPN for a moment whenever an interface is replaced. Each
// server, and often each reconnect, assigns another inner address, so instead of a new interface
// the packets are rewritten between the address of the interface and the assigned one. The same
// is done for the DNS servers, which are usually reachable through their own server only.
//
// IPv4 only: an interface with an IPv6 address is replaced as before. Not thread-safe.

#pragma once

#include <array>
#include <cstddef>
#include <cstdint>
#include <cstring>
#include <memory>
#include <utility>
#include <vector>

namespace hardvpn {

class AddressMap
{
  public:
    // In network byte order, as in a packet.
    using Address = std::uint32_t;

    void clear()
    {
        active_ = false;
        dns_.clear();
        dns_flows_.reset();
    }

    // dns holds pairs of the server known to the interface and the one to ask instead.
    void set(Address interface_address, Address assigned, std::vector<std::pair<Address, Address>> dns)
    {
        clear();
        interface_ = interface_address;
        assigned_ = assigned;
        dns_ = std::move(dns);
        // The flow table counts from 1 in a byte.
        if (dns_.size() > MAX_DNS)
            dns_.resize(MAX_DNS);
        if (!dns_.empty())
            dns_flows_ = std::make_unique<DnsFlows>();
        active_ = interface_ != assigned_ || !dns_.empty();
    }

    // A packet from the phone to the server.
    void outbound(std::uint8_t *packet, std::size_t size)
    {
        Header h;
        if (!active_ || !parse(packet, size, h))
            return;
        if (read(packet + SOURCE) == interface_)
            replace(h, SOURCE, assigned_);
        if (!dns_.empty() && h.has_ports && is_dns(read_port(h.payload + 2)))
        {
            const Address target = read(packet + DESTINATION);
            std::uint8_t entry = 0;
            for (std::size_t i = 0; i < dns_.size() && !entry; i++)
            {
                if (dns_[i].first == target)
                    entry = static_cast<std::uint8_t>(i + 1);
            }
            flow(h, read_port(h.payload)) = entry;
            if (entry)
                replace(h, DESTINATION, dns_[entry - 1].second);
        }
        if (Header inner; icmp_error(h, inner) && read(inner.packet + DESTINATION) == interface_)
            replace(inner, DESTINATION, assigned_);
    }

    // A packet from the server to the phone.
    void inbound(std::uint8_t *packet, std::size_t size)
    {
        Header h;
        if (!active_ || !parse(packet, size, h))
            return;
        if (read(packet + DESTINATION) == assigned_)
            replace(h, DESTINATION, interface_);
        if (!dns_.empty() && h.has_ports && is_dns(read_port(h.payload)))
        {
            const std::uint8_t entry = flow(h, read_port(h.payload + 2));
            if (entry && dns_[entry - 1].second == read(packet + SOURCE))
                replace(h, SOURCE, dns_[entry - 1].first);
        }
        // The phone matches an error to its connection by the packet quoted in it.
        if (Header inner; icmp_error(h, inner) && read(inner.packet + SOURCE) == assigned_)
            replace(inner, SOURCE, interface_);
    }

  private:
    static constexpr std::size_t SOURCE = 12;
    static constexpr std::size_t DESTINATION = 16;
    static constexpr std::size_t HEADER_CHECKSUM = 10;
    static constexpr std::size_t MIN_HEADER = 20;
    static constexpr std::size_t MAX_DNS = 8;
    static constexpr std::uint8_t ICMP = 1;
    static constexpr std::uint8_t TCP = 6;
    static constexpr std::uint8_t UDP = 17;

    // By protocol and port of the phone; 0 means the phone asked that server itself.
    using DnsFlows = std::array<std::array<std::uint8_t, 65536>, 2>;

    struct Header
    {
        std::uint8_t *packet = nullptr;
        std::uint8_t *payload = nullptr;
        // Null when the packet carries none, or only a later fragment of it.
        std::uint8_t *checksum = nullptr;
        std::uint8_t *end = nullptr;
        std::uint8_t protocol = 0;
        bool has_ports = false;
        bool first_fragment = false;
    };

    static Address read(const std::uint8_t *at)
    {
        Address value;
        std::memcpy(&value, at, sizeof(value));
        return value;
    }

    static std::uint16_t read_port(const std::uint8_t *at)
    {
        return static_cast<std::uint16_t>(at[0] << 8 | at[1]);
    }

    // Plain DNS and DNS over TLS, which Android tries by itself with the servers of a VPN.
    static bool is_dns(std::uint16_t port)
    {
        return port == 53 || port == 853;
    }

    std::uint8_t &flow(const Header &h, std::uint16_t port)
    {
        return (*dns_flows_)[h.protocol == TCP ? 1 : 0][port];
    }

    static bool parse(std::uint8_t *packet, std::size_t size, Header &h)
    {
        if (size < MIN_HEADER || packet[0] >> 4 != 4)
            return false;
        const std::size_t header = (packet[0] & 0x0f) * 4u;
        if (header < MIN_HEADER || header > size)
            return false;
        h.packet = packet;
        h.payload = packet + header;
        h.end = packet + size;
        h.protocol = packet[9];
        h.first_fragment = ((packet[6] & 0x1f) | packet[7]) == 0;
        const std::size_t left = size - header;
        h.has_ports = h.first_fragment && (h.protocol == TCP || h.protocol == UDP) && left >= 4;
        if (h.has_ports && h.protocol == TCP && left >= 18)
            h.checksum = h.payload + 16;
        else if (h.has_ports && h.protocol == UDP && left >= 8 && (h.payload[6] | h.payload[7]))
            h.checksum = h.payload + 6;
        return true;
    }

    // The checksum of the error stays valid: the quoted header sums up to the same value.
    static bool icmp_error(const Header &h, Header &inner)
    {
        if (h.protocol != ICMP || !h.first_fragment || h.end - h.payload < 8)
            return false;
        const std::uint8_t type = h.payload[0];
        if (type != 3 && type != 11 && type != 12)
            return false;
        if (!parse(h.payload + 8, static_cast<std::size_t>(h.end - h.payload - 8), inner))
            return false;
        inner.checksum = nullptr;
        return true;
    }

    static void replace(const Header &h, std::size_t field, Address value)
    {
        std::uint8_t *at = h.packet + field;
        adjust(h.packet + HEADER_CHECKSUM, at, value, false);
        if (h.checksum)
            adjust(h.checksum, at, value, h.protocol == UDP);
        std::memcpy(at, &value, sizeof(value));
    }

    // RFC 1624, equation 3. A sum of 16-bit words does not depend on the byte order.
    static void adjust(std::uint8_t *checksum, const std::uint8_t *field, Address value, bool zero_means_none)
    {
        std::uint16_t before[2], after[2], sum16;
        std::memcpy(before, field, sizeof(before));
        std::memcpy(after, &value, sizeof(after));
        std::memcpy(&sum16, checksum, sizeof(sum16));
        std::uint32_t sum = static_cast<std::uint16_t>(~sum16);
        for (int i = 0; i < 2; i++)
            sum += static_cast<std::uint32_t>(static_cast<std::uint16_t>(~before[i])) + after[i];
        sum = (sum & 0xffff) + (sum >> 16);
        sum = (sum & 0xffff) + (sum >> 16);
        sum16 = static_cast<std::uint16_t>(~sum);
        if (zero_means_none && sum16 == 0)
            sum16 = 0xffff;
        std::memcpy(checksum, &sum16, sizeof(sum16));
    }

    bool active_ = false;
    Address interface_ = 0;
    Address assigned_ = 0;
    std::vector<std::pair<Address, Address>> dns_;
    std::unique_ptr<DnsFlows> dns_flows_;
};

} // namespace hardvpn
