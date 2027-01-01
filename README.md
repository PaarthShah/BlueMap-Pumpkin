# BlueMap-Pumpkin

A [BlueMap](https://github.com/BlueMap-Minecraft/BlueMap) addon that adds support for the `.pump` region-files of
[Pumpkin](https://pumpkinmc.org/) servers, and shows the online players on the map.

Tested with BlueMap 5.31 and Pumpkin 0.3.1 (Minecraft 26.4.1).

## Usage

BlueMap can't run as a Pumpkin plugin, so its CLI runs next to the server:

1. Download the BlueMap **CLI** jar and run it once to generate its configs.
2. Download the jar of this addon from the [releases](https://github.com/PaarthShah/BlueMap-Pumpkin/releases), and put it
   into BlueMap's `config/packs` folder.
3. Point the map-configs to your Pumpkin world, and run `java -jar bluemap-cli.jar -v 26.4.1 -r -u -w`
   (render, watch for changes, and serve the web-map).

## Live players

To see players on the map, the server also needs the Pumpkin plugin from the same release:

1. Put `BlueMap-Pumpkin-<version>.wasm` into the `plugins` folder of your Pumpkin server.
2. The plugin needs the permission to write to its own data-folder. Pumpkin asks for it in the console on the first start.
   If your server runs without an interactive console, allow it in `pumpkin.toml` instead:
   ```toml
   [plugins.overrides."bluemap-pumpkin"]
   allowed_permissions = ["fs.write.data"]
   ```
3. Run BlueMap with `-u` and `-w` as above.

The addon creates BlueMap's usual `config/plugin.conf`, where you can change which players are hidden. All options work like
they do in the BlueMap plugins, restart BlueMap after changing them. By default, players that are invisible, vanished or in
spectator-mode are hidden, **and everyone else is visible to anyone who can open the map**.

- `hide-vanished`: Pumpkin has no official way to tell if a player is vanished, so this hides players that another player is
  not allowed to see. If a player vanishes while nobody else is online, they stay on the map until someone else joins.
- `write-players-interval` has no effect, since players are always written to the map-storage.

The plugin writes the players to `plugins/data/bluemap-pumpkin/players.json`. The addon looks for that file in the folders
above your world, so if BlueMap runs in a container, mount the `plugins/data/bluemap-pumpkin` folder next to the world as well.

## Limitations

- There are no in-game commands.
- Only works with the BlueMap CLI, not with the BlueMap plugins/mods.
- Only supports the current version (4) of Pumpkin's chunk-format. Pumpkin upgrades older worlds on startup.

## Building

- The addon: `./gradlew build` with JDK 25 or newer, the jar will be in `build/libs`.
- The Pumpkin plugin: `cargo build --release --target wasm32-wasip3` in the `pumpkin-plugin` folder
  (needs `rustup target add wasm32-wasip3` once).

Every push is also built by GitHub Actions, with both files attached to the run as an artifact. To publish a release, set the
version in `build.gradle.kts` and `pumpkin-plugin/Cargo.toml`, and push a matching tag (e.g. `v1.1.0`).

## License

MIT, parts of the code are based on BlueMap. See [LICENSE](LICENSE).
