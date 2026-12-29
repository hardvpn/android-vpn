package com.v2ray.ang.dto

import android.content.Context
import com.v2ray.ang.dto.entities.ProfileEntry

data class CoreConfigContext(
    val context: Context,
    val guid: String,
    val isCustom: Boolean = false,
    val entry: ProfileEntry? = null,
    val routingDomainRules: List<RoutingDomainRule> = emptyList(),
) {
    data class RoutingDomainRule(
        val domain: List<String>,
        val outboundTag: String,
    )
}
