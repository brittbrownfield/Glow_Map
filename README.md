# Glow Map

A navigation app with a glowing day, dusk and night map style, built on MapLibre and OpenStreetMap.

- Maps: OpenFreeMap tiles, styled in `app/src/main/kotlin/app/glowmap/GlowStyle.kt`.
- Search: Photon. Routes: the public OSRM server. Both use OpenStreetMap data.
- Each push to `main` builds a signed APK and publishes it as the `glow-map-latest` release.
  The build needs a `GLOW_KEY_PASSWORD` repository secret of 8 or more characters.

`preview/` holds the first style preview.

## Install

Download `glow-map.apk` from the latest release:
https://github.com/brittbrownfield/Glow_Map/releases/download/glow-map-latest/glow-map.apk

## Android Auto

The app shows in Android Auto as a navigation app. Because it isn't from the Play Store, turn on
**Unknown sources** in Android Auto's developer settings first.

## Live traffic

Traffic comes from TomTom. Add a free TomTom API key as the `TOMTOM_API_KEY`
repository secret (Settings → Secrets and variables → Actions) and the next
build gets traffic-timed routes, slow roads on the map and incident pins.
Without it, the app routes with the free OSRM server and no traffic.
