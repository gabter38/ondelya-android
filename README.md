# Dandelya pour Android

Application de musique pour Android : recherche, tops, import de playlists (YouTube, Spotify,
Deezer et autres), paroles, fondu enchaîné et téléchargements.

## Télécharger

**[Télécharger Dandelya.apk](https://github.com/sdqnqsldhjoqsndjbqsijdbnqsjhdb/dandelya-android/releases/latest/download/Dandelya.apk)** (Android 7 ou plus récent)

Ouvre le fichier sur ton téléphone et autorise l'installation depuis ton navigateur quand
Android le demande.

À chaque lancement, l'application télécharge la dernière version publiée ici et ouvre
l'installateur. Android demande une autorisation la première fois, et peut demander une
confirmation à l'installation.

## Compiler

Il faut le JDK 25 (Temurin), le SDK Android 37.1, le NDK et CMake indiqués dans
`opusDecoder/build.gradle.kts`.

```
git submodule update --init
./gradlew :androidApp:assembleRelease
```

La signature utilise les variables `KEYSTORE_PATH`, `KEYSTORE_PASSWORD`, `KEY_ALIAS` et
`KEY_PASSWORD`. La clé n'est pas dans le dépôt.

## Publier une version

Augmenter `appVersion` dans `gradle.properties` et `versionCode` dans
`androidApp/build.gradle.kts`, puis ajouter les notes dans `notes/<version>.md`.

Ajouter les secrets `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`
et `DISCORD_CLIENT_SECRET` (client secret de l'application Discord de Dandelya)
dans les réglages GitHub du dépôt. Chaque push sur `main` lance le workflow **Publication** :
il compile, signe et publie `Dandelya.apk` avec ses notes (ou remplace ceux de la release
existante pour la même version). Le workflow peut aussi être lancé à la main depuis l'onglet
**Actions** ou par un push sur la branche `publication`.

## Application Discord

La connexion et la présence Discord utilisent l'application Discord de Dandelya
(identifiant `1583099995660357664`). Dans le portail développeur Discord, pour cette
application :

- **OAuth2 > Redirects** : ajouter `metrolist-auth://discord/callback`.
- **Discord Social SDK > Getting Started** : remplir le formulaire et valider. Sans cela,
  Discord refuse l'autorisation `sdk.social_layer_presence`.
- Copier le **Client Secret** dans le secret GitHub `DISCORD_CLIENT_SECRET`, puis relancer
  le workflow **Publication** (si le secret est réinitialisé, il faut refaire une version).

## Origine et licence

Dandelya pour Android est une version modifiée de
[Metrolist](https://github.com/MetrolistGroup/Metrolist) 14.0.1, modifiée à partir de novembre
2026 : nom, logo, couleur, mise à jour obligatoire depuis ce dépôt, envoi de rapports et demande
de dons désactivés. Le README d'origine est dans [README.metrolist.md](README.metrolist.md).

Distribuée sous licence [GPL-3.0](LICENSE). Dandelya n'est affiliée ni à YouTube, ni à Spotify,
ni à Deezer.
