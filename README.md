# Toca

Player de música e vídeo para Android (Kotlin, Media3/ExoPlayer), com acessibilidade (TalkBack), FLAC/MP3/OGG/Opus e mais,
links do PeerTube e download por link via yt-dlp.

## Build
Cada push na `main` roda o workflow **Build APK**; o APK sai como artefato `Toca-apk` na aba Actions.

Local: `ANDROID_HOME=/caminho/do/sdk ./gradlew :app:assembleRelease`

## Assinatura
`toca.keystore` está no repositório para que todo build seja assinado com a mesma chave (atualizações por cima).
**Mantenha o repositório privado.** Se for torná-lo público, gere outra chave e guarde-a como secret.
