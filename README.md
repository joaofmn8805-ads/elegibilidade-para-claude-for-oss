# Baixa Tudo

App para Android que baixa vídeos e áudios do YouTube e do Instagram, com yt-dlp e ffmpeg rodando dentro do próprio celular.

- Vídeo em MP4, MKV, WebM ou MOV, até a melhor qualidade do site
- Só o áudio em MP3, M4A, Opus, FLAC, WAV ou original
- **Trechos**: marque início e fim (`1:30`, `1:02:15`), escolha um capítulo ou tire vários trechos do mesmo vídeo
- Barra de progresso com velocidade e tempo restante, na tela e na notificação
- Shorts, Reels, playlists e canais, com seleção do que baixar
- Legenda dentro do vídeo em português, inglês ou espanhol
- Recebe links pelo botão **Compartilhar** do YouTube e do Instagram
- O yt-dlp se atualiza sozinho uma vez por dia

## Instalar

Precisa de Android 10 ou mais novo.

1. No celular, abra o [site de download](https://joaofmn8805-ads.github.io/elegibilidade-para-claude-for-oss/) e baixe o `baixa-tudo.apk`. Se ele não instalar, use o `baixa-tudo-celular-antigo.apk`.
2. Abra o arquivo e permita instalar apps dessa fonte. O Android avisa que o app não veio da Play Store.

## O que ele não faz

- Não baixa fotos, só vídeo e áudio.
- Não baixa vídeo com DRM nem conteúdo a que você não tem acesso.
- Muitos posts do Instagram exigem login: **Ajustes → Entrar no Instagram**. O login é na página do próprio Instagram, e a sessão fica só no celular. O Instagram pode bloquear contas com uso automático.

Baixe só o que você tem direito de baixar. Os termos do YouTube e do Instagram restringem downloads.

## Compilar

Com o JDK 17 ou mais novo e o SDK do Android 35:

```sh
cd android && ./gradlew assembleRelease
```

Os APKs saem em `android/app/build/outputs/apk/release/`. Para que uma versão nova instale por cima da antiga, assine sempre com a mesma chave: ponha o `.jks` na pasta `android/` e crie `android/chave.properties` com `arquivo=`, `senha=` e `apelido=`. Os dois ficam fora do Git.

O site e os APKs prontos ficam na ramificação `gh-pages`.

## Por dentro

- `assets/index.html`: a tela
- `assets/trabalhador.py`: análise e download, num processo Python separado
- `Motor.kt`: prepara, roda e atualiza o yt-dlp
- `Fila.kt` e `Servico.kt`: fila, gravação na Galeria e notificação
- `testes/testar.py`: testa o motor no computador
- `androidTest/FluxoTest.kt`: baixa e corta de verdade dentro de um Android

Licença GPL-3.0, a mesma do [youtubedl-android](https://github.com/yausername/youtubedl-android), que traz o Python e o ffmpeg para o Android.
