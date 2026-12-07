Safe for macOS 1.3.0 — changes since 1.2.0.

## What's new

- **Import mnemonic:** My Keys → Add new key → Import mnemonic… ports keys from another wallet's 12–24 word BIP39 phrase, as Safe for Android and iOS do. Pick the wallet's derivation path, page through its addresses shown as FID, BTC, ETH, DOGE, LTC or TRX, and tick the ones to keep. Keys already here keep their labels. Safe never creates or keeps a phrase.
- **QR export item by item:** each key, secret or multisig item starts on a code of its own, so a lost or misordered code loses only that item. Each code is labelled "Item 3 of 12" and "Part 1 of 2". Pick a density (Easy, Standard, Dense), and save PNGs named in scan order. Every code is read back before it is shown. Importing takes several images from files in name order, says how many items are in, and recovers past a damaged one.
- **Decrypt** accepts raw Bitcore ECIES ciphers.
- The Prikey Converter's "Mnemonic (12 words)" target, which in fact wrote 24 words, is now "Key as 24 words (not a wallet phrase)": those words encode the key itself.
