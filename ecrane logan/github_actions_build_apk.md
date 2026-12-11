name: Build Dacia Logan 3 Android Auto APK

on:
  push:
    branches: [ main, master ]
  workflow_dispatch:

jobs:
  build-apk:
    runs-on: ubuntu-latest

    steps:
      - name: Checkout cod sursă
        uses: actions/checkout@v4

      - name: Configurare JDK 17
        uses: actions/setup-java@v4
        with:
          java-version: '17'
          distribution: 'temurin'

      - name: Configurare Android SDK
        uses: android-actions/setup-android@v3

      - name: Inițializare Gradle Wrapper (dacă lipsește)
        run: |
          if [ ! -f ./gradlew ]; then
            gradle wrapper --gradle-version 8.5
          fi
          chmod +x ./gradlew

      - name: Compilare Debug APK
        run: ./gradlew assembleDebug --no-daemon

      - name: Încărcare APK gata de instalat
        uses: actions/upload-artifact@v4
        with:
          name: Dacia-Logan3-OBD2-Dashboard-APK
          path: app/build/outputs/apk/debug/app-debug.apk
          retention-days: 30