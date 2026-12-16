# Room with Android Keystore AES-256-GCM and Encrypted Export

Tunnel Gum stores **Profile** metadata in Room and encrypts sensitive credentials (passwords and IPsec PSKs) directly using AES-256-GCM keys backed by Android Keystore, avoiding deprecated `EncryptedSharedPreferences`. Configuration export supports both passphrase-encrypted `.tgum` archives (PBKDF2 + AES-GCM) containing secrets and redacted plaintext JSON with secrets stripped for safe template sharing.

## Considered Options

- **`EncryptedSharedPreferences` (`androidx.security:security-crypto`)**: Rejected because the library is deprecated by Google and splits relational **Profile** data across two stores.
- **Plaintext JSON export with credentials included**: Rejected due to high risk of accidental credential leaks when backing up or sharing configurations.

## Consequences

- All credential encryption and decryption flows must be wrapped behind a dedicated crypto boundary so unit tests can run deterministically on the JVM without hardware Keystore dependencies.
- Both `.tgum` and redacted JSON formats must carry a schema version field for forward-compatible imports.
