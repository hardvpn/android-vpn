package com.v2ray.ang.handler

import com.v2ray.ang.dto.entities.RulesetItem

/** Decisions behind the default routing rules, kept free of storage and Android types for tests. */
internal object RoutingDefaults {

    /** True when [saved] still is [preset]; ids are assigned locally and say nothing about edits. */
    fun isUntouched(saved: List<RulesetItem>, preset: List<RulesetItem>?): Boolean =
        !preset.isNullOrEmpty() && saved.map { it.copy(id = "") } == preset.map { it.copy(id = "") }
}
