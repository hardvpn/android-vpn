package com.v2ray.ang.enums

enum class RoutingType(val fileName: String) {
    WHITE("custom_routing_white"),

    /** Default: recognised Iranian, Chinese and Russian sites open without the proxy. */
    DIRECT_IR_CN_RU("custom_routing_direct_ir_cn_ru")
}
