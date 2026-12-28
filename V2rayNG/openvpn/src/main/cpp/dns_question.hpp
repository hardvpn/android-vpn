// A small DNS question as a whole IPv4 packet, to find out whether a server still forwards traffic.

#pragma once

#include <array>
#include <cstddef>
#include <cstdint>
#include <cstring>

namespace hardvpn {

// Below the ports that Android gives to apps, so an answer to it is never meant for the phone.
constexpr std::uint16_t QUESTION_PORT = 1021;

// IPv4 and UDP header, DNS header, and the root domain with type NS, class IN.
using DnsQuestion = std::array<std::uint8_t, 20 + 8 + 12 + 5>;

// Addresses in network byte order.
inline DnsQuestion dns_question(std::uint32_t source, std::uint32_t target)
{
    DnsQuestion p{};
    p[0] = 0x45;
    p[3] = static_cast<std::uint8_t>(p.size());
    p[8] = 64; // Time to live.
    p[9] = 17; // UDP.
    std::memcpy(&p[12], &source, 4);
    std::memcpy(&p[16], &target, 4);
    std::uint32_t sum = 0;
    for (std::size_t i = 0; i < 20; i += 2)
        sum += static_cast<std::uint32_t>(p[i] << 8 | p[i + 1]);
    sum = (sum & 0xffff) + (sum >> 16);
    sum = (sum & 0xffff) + (sum >> 16);
    p[10] = static_cast<std::uint8_t>(~sum >> 8);
    p[11] = static_cast<std::uint8_t>(~sum);
    p[20] = QUESTION_PORT >> 8;
    p[21] = QUESTION_PORT & 0xff;
    p[23] = 53;
    p[25] = static_cast<std::uint8_t>(p.size() - 20);
    // No UDP checksum: IPv4 allows that.
    p[28] = 0x48; // The transaction, "HV".
    p[29] = 0x56;
    p[30] = 1; // Recursion desired.
    p[33] = 1; // One question.
    p[42] = 2; // NS; the name before it is empty.
    p[44] = 1; // IN.
    return p;
}

inline bool is_dns_answer(const std::uint8_t *packet, std::size_t size)
{
    if (size < 40 || packet[0] != 0x45 || packet[9] != 17)
        return false;
    return packet[20] == 0 && packet[21] == 53 && packet[22] == QUESTION_PORT >> 8 && packet[23] == (QUESTION_PORT & 0xff) &&
           packet[28] == 0x48 && packet[29] == 0x56;
}

} // namespace hardvpn
