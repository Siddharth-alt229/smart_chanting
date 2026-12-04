package com.smartchanting.tab.media.id

import java.util.UUID

interface IdGenerator {
    fun newId(): String
}

class UuidV4IdGenerator : IdGenerator {
    override fun newId(): String = UUID.randomUUID().toString()
}