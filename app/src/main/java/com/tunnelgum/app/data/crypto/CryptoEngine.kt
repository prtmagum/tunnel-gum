package com.tunnelgum.app.data.crypto

interface CryptoEngine {
    fun encrypt(plaintext: String): String

    fun decrypt(ciphertext: String): String
}
