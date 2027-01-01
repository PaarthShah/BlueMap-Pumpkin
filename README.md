# BlueMap-Pumpkin

A [BlueMap](https://github.com/BlueMap-Minecraft/BlueMap) addon that adds support for the `.pump` region-files of
[Pumpkin](https://pumpkinmc.org/) servers.

Tested with BlueMap 5.31 and Pumpkin 0.3.1 (Minecraft 26.4.1).

## Usage

BlueMap can't run as a Pumpkin plugin, so its CLI runs next to the server:

1. Download the BlueMap **CLI** jar and run it once to generate its configs.
2. Download the jar of this addon from the [releases](https://github.com/PaarthShah/BlueMap-Pumpkin/releases), and put it
   into BlueMap's `config/packs` folder.
3. Point the map-configs to your Pumpkin world, and run `java -jar bluemap-cli.jar -v 26.4.1 -r -u -w`
   (render, watch for changes, and serve the web-map).

## Limitations

- Map only: no live player-markers or in-game commands.
- Only works with the BlueMap CLI, not with the BlueMap plugins/mods.
- Only supports the current version (4) of Pumpkin's chunk-format. Pumpkin upgrades older worlds on startup.

## Building

`./gradlew build` with JDK 25 or newer, the addon will be in `build/libs`.

Every push is also built by GitHub Actions, with the jar attached to the run as an artifact. To publish a release, set the
`version` in `build.gradle.kts` and push a matching tag (e.g. `v1.0.0`).

## License

MIT, parts of the code are based on BlueMap. See [LICENSE](LICENSE).
