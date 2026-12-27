<p align="center">
  <img src="./images/icon.png" alt="AndroidIDE Dev" width="80" height="80"/>
</p>

<h2 align="center"><b>AndroidIDE Dev</b></h2>
<p align="center">
  An IDE to develop real, Gradle-based Android applications on Android devices.
<p><br>

<p align="center">
<!-- Latest release -->
<img src="https://img.shields.io/github/v/release/Wadamzmail/AndroidIDE?include_prereleases&amp;label=latest%20release" alt="Latest release">
<!-- Build and test -->
<img src="https://github.com/Wadamzmail/AndroidIDE/actions/workflows/build.yml/badge.svg" alt="Builds and tests">
<!--Downloads -->
<img src="https://img.shields.io/github/downloads/Wadamzmail/AndroidIDE/total" alt="Downloads">
<!-- CodeFactor -->
<img src="https://www.codefactor.io/repository/github/Wadamzmail/androidide/badge/main" alt="CodeFactor">
<!-- Crowdin -->
<a href="https://crowdin.com/project/androidide"><img src="https://badges.crowdin.net/androidide/localized.svg" alt="Crowdin"></a>
<!-- License -->
<img src="https://img.shields.io/badge/License-GPLv3-blue.svg" alt="License"></p>

<p align="center">
  <a href="https://docs.androidide.com/">Explore the docs »</a> &nbsp; &nbsp;
</p>

<p align="center">
  <a href="https://github.com/Wadamzmail/AndroidIDE/issues/new?labels=bug&template=BUG.yml&title=%5BBug%5D%3A+">Report a bug</a> &nbsp; &#8226; &nbsp;
  <a href="https://github.com/Wadamzmail/AndroidIDE/issues/new?labels=feature&template=FEATURE.yml&title=%5BFeature%5D%3A+">Request a feature</a> &nbsp; &#8226; &nbsp;
  <a href="https://t.me/androidide_discussions">Join us on Telegram</a>
</p>

## Features

- [x] Gradle support.
- [x] `JDK 21` available for use.
- [x] Terminal with necessary packages.
- [x] Custom environment variables (for Build & Terminal).
- [x] SDK Manager (Available via terminal).
- [x] API information for classes and their members (since, removed, deprecated).
- [x] Log reader (shows your app's logs in real-time)
- [x] Language servers
    - [x] Java
    - [x] XML
    - [x] Kotlin
- [ ] UI Designer
    - [x] Layout inflater
    - [x] Resolve resource references
    - [x] Auto-complete resource values when user edits attributes using the attribute editor
    - [x] Drag & Drop
    - [x] Visual attribute editor
    - [x] Android Widgets
- [ ] String Translator
- [x] Asset Studio (Drawable & Icon Maker)
- [x] Git
- [x] Jetpack Compose preview (with the [Jetpack Compose Preview plugin](https://github.com/Wadamzmail/addons/tree/main/plugins/Jetpack-Compose-Preview))
- [x] Plugin Creator (Create sub-modules or plugins inside your project)

## Installation

[<img src="https://fdroid.gitlab.io/artwork/badge/get-it-on.svg"
    alt="Get it on F-Droid"
    height="80">](https://f-droid.org/packages/dev.mutwakil.androidide)
[<img src="https://github.com/Kunzisoft/Github-badge/raw/main/get-it-on-github.svg"
    alt="Get it on F-Droid"
    height="80">](https://github.com/AndroidIDE-Pro/AndroidIDE/releases)

> _Please install AndroidIDE from trusted sources only i.e._
> - [_The AndroidIDE website_](https://androidide.com)
> - [_GitHub Releases_](https://github.com/AndroidIDE-Pro/AndroidIDE/releases)
> - [_GitHub Actions_](https://github.com/AndroidIDE-Pro/AndroidIDE/actions?query=branch%3Adev+event%3Apush)
> - [_F-Droid_](https://f-droid.org/packages/dev.mutwakil.androidide/)

- Download the AndroidIDE APK from the mentioned trusted sources.
- Follow the
  instructions [here](https://docs.androidide.com/tutorials/get-started.html) to
  install the build tools.

## Limitations

- For working with projects in AndroidIDE, your project must use Android Gradle Plugin v7.2.0 or
  newer. Projects with older AGP must be migrated to newer versions.
- SDK Manager is already included in Android SDK and is accessible in AndroidIDE via its Terminal.
  But, you cannot use it to install some tools (like NDK) because those tools are not built for
  Android.
- No official NDK support because we haven't built the NDK for Android.

The app is still being developed actively. It's in beta stage and may not be stable. if you have any
issues using the app, please let us know.

## Contributing

See the [contributing guide](./CONTRIBUTING.md).

For translations, visit the [Crowdin project page](https://crowdin.com/project/androidide).

## Special thanks to Code on the Go

A large part of what AndroidIDE-Dev can do today comes from the team behind [Code on the Go](https://github.com/appdevforall/CodeOnTheGo), by [App Dev for All](https://github.com/appdevforall):

- The plugin system: `plugin-api`, `plugin-manager` and the plugin builder
- The plugins and templates in [appdevforall/addons](https://github.com/appdevforall/addons)
- The `.ait` template format and most of the built-in project templates
- Plugin terminal sessions
- The bundled SQLite build used by the code index, and many fixes to the editor and language support

Thank you for keeping the project moving, for building it in the open, and for the care that shows in the code, the tests and the documentation. This project stands on your work.

## Thanks to

- [Rosemoe](https://github.com/Rosemoe) for the
  awesome [CodeEditor](https://github.com/Rosemoe/sora-editor)
- [Termux](https://github.com/termux) for [Terminal Emulator](https://github.com/termux/termux-app)
- [Bogdan Melnychuk](https://github.com/bmelnychuk)
  for [AndroidTreeView](https://github.com/bmelnychuk/AndroidTreeView)
- [George Fraser](https://github.com/georgewfraser) for
  the [Java Language Server](https://github.com/georgewfraser/java-language-server)
- [Appdevforall](https://github.com/appdevforall) for the
  awesome [CodeOnTheGo](https://github.com/appdevforall/CodeOnTheGo)
- [Mohammed-Baqer-null](https://github.com/Mohammed-Baqer-null) for the
  awesome [Android Code Studio](https://github.com/AndroidCSOfficial/android-code-studio)  
Thanks to all the developers who have contributed to this project.

<p>This project is supported by:</p>
<p>
  <a href="https://m.do.co/c/54add371d1d7">
    <img src="https://opensource.nyc3.cdn.digitaloceanspaces.com/attribution/assets/SVG/DO_Logo_horizontal_blue.svg" width="201px">
  </a>
</p>

## Contact Us

- [Website](https://m.androidide.com)
- [Telegram](https://t.me/androidide_discussions)

## License

```
AndroidIDE is free software: you can redistribute it and/or modify
it under the terms of the GNU General Public License as published by
the Free Software Foundation, either version 3 of the License, or
(at your option) any later version.

AndroidIDE is distributed in the hope that it will be useful,
but WITHOUT ANY WARRANTY; without even the implied warranty of
MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
GNU General Public License for more details.

You should have received a copy of the GNU General Public License
along with AndroidIDE.  If not, see <https://www.gnu.org/licenses/>.
```

Any violations to the license can be reported either by opening an issue or writing a mail to us
directly.
