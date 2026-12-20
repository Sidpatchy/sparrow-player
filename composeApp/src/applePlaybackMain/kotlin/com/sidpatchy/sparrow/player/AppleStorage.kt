@file:OptIn(com.russhwolf.settings.ExperimentalSettingsImplementation::class)

package com.sidpatchy.sparrow.player

import com.russhwolf.settings.KeychainSettings

internal open class AppleStorage(service: String) : MobileStorage() {
    private val secrets = KeychainSettings(service)

    override suspend fun readCredential(connection: SavedConnection) =
        secrets.getStringOrNull(connection.credentialId)

    override suspend fun saveCredential(connection: SavedConnection, secret: String) =
        secrets.putString(connection.credentialId, secret)

    override suspend fun clearCredential(connection: SavedConnection) =
        secrets.remove(connection.credentialId)
}
