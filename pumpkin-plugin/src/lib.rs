//! Writes the online players to a file, for the BlueMap-Pumpkin addon to read.
//!
//! This only collects data, what is shown on the map is decided by the addon (see BlueMap's `plugin.conf`).

use std::{
    collections::HashSet,
    fs, io,
    sync::{Mutex, PoisonError},
};

use pumpkin_plugin_api::{
    Context, Player, Plugin, PluginMetadata, Result, Server,
    host::{
        common::{BlockPos, GameMode},
        status_effect::StatusEffectType,
    },
    permissions, register_plugin, scheduler,
    uuid::Uuid,
};
use serde_json::{Value, json};

/// Increased on incompatible changes, has to match the version in `ServerPlayers.java`
const FORMAT_VERSION: u32 = 1;
const UPDATE_INTERVAL_TICKS: u64 = 10;

// the data-folder of the plugin (plugins/data/bluemap-pumpkin) is mounted as "data"
const FILE: &str = "data/players.json";
const TEMP_FILE: &str = "data/players.json.tmp";

/// Limits how many other players are asked if they can see a player
const MAX_OBSERVERS: usize = 64;

static VANISHED: Mutex<Option<HashSet<(u64, u64)>>> = Mutex::new(None);

struct BlueMapPlugin;

impl Plugin for BlueMapPlugin {
    fn new() -> Self {
        Self
    }

    fn metadata(&self) -> PluginMetadata {
        PluginMetadata {
            name: env!("CARGO_PKG_NAME").into(),
            version: env!("CARGO_PKG_VERSION").into(),
            authors: vec!["Paarth Shah".into()],
            description:
                "Shows the online players on your BlueMap, together with the BlueMap-Pumpkin addon"
                    .into(),
            dependencies: Vec::new(),
            permissions: vec![permissions::FS_WRITE_DATA.into()],
        }
    }

    async fn on_load(&self, _context: Context) -> Result<()> {
        write(&[]).map_err(|err| format!("Failed to write '{FILE}': {err}"))?;
        scheduler::schedule_repeating_task(
            UPDATE_INTERVAL_TICKS,
            UPDATE_INTERVAL_TICKS,
            |server| async move {
                if let Err(err) = write(&collect_players(&server)) {
                    tracing::warn!("Failed to write '{FILE}': {err}");
                }
            },
        );
        Ok(())
    }

    async fn on_unload(&self, _context: Context) -> Result<()> {
        fs::remove_file(FILE).map_err(|err| err.to_string())
    }
}

/// Replaces the file in one step, so it is never read while it is only partly written
fn write(players: &[Value]) -> io::Result<()> {
    fs::write(
        TEMP_FILE,
        json!({ "version": FORMAT_VERSION, "players": players }).to_string(),
    )?;
    fs::rename(TEMP_FILE, FILE)
}

fn collect_players(server: &Server) -> Vec<Value> {
    let players = server.get_all_players();
    let vanished = update_vanished(server, &players);
    players
        .iter()
        .map(|player| to_json(player, vanished.contains(&key(player.get_id()))))
        .collect()
}

fn to_json(player: &Player, vanished: bool) -> Value {
    let world = player.get_world();
    let position = player.get_position();
    let block = BlockPos {
        x: position.0.floor() as i32,
        y: position.1.floor() as i32,
        z: position.2.floor() as i32,
    };

    json!({
        "uuid": format_uuid(player.get_id()),
        "name": player.get_name(),
        "world": world.get_name(),
        "dimension": world.get_dimension(),
        "x": position.0,
        "y": position.1,
        "z": position.2,
        "pitch": player.get_pitch(),
        "yaw": player.get_yaw(),
        "gamemode": match player.get_gamemode() {
            GameMode::Survival => "survival",
            GameMode::Creative => "creative",
            GameMode::Adventure => "adventure",
            GameMode::Spectator => "spectator",
        },
        "sneaking": player.is_sneaking(),
        "invisible": player.has_effect(StatusEffectType::Invisibility),
        "vanished": vanished,
        "skyLight": world.get_sky_light(block),
        "blockLight": world.get_block_light(block),
    })
}

/// Pumpkin has no "vanished" state, but vanish-plugins have to hide the player from the other players.
/// So a player counts as vanished if there is someone who is not allowed to see them.
///
/// While there is nobody else online to compare with, players stay as they were.
fn update_vanished(server: &Server, players: &[Player]) -> HashSet<(u64, u64)> {
    let mut guard = VANISHED.lock().unwrap_or_else(PoisonError::into_inner);
    let previous = guard.take().unwrap_or_default();

    let mut vanished = HashSet::new();
    for player in players {
        let id = player.get_id();
        let mut observers = players
            .iter()
            .filter(|observer| key(observer.get_id()) != key(id))
            .take(MAX_OBSERVERS)
            .peekable();

        let is_vanished = if observers.peek().is_none() {
            previous.contains(&key(id))
        } else {
            observers.any(|observer| {
                server
                    .get_player_by_uuid(id)
                    .is_some_and(|player| !observer.can_see_player(player))
            })
        };
        if is_vanished {
            vanished.insert(key(id));
        }
    }

    *guard = Some(vanished.clone());
    vanished
}

const fn key(id: Uuid) -> (u64, u64) {
    (id.high, id.low)
}

fn format_uuid(id: Uuid) -> String {
    let hex = format!("{:016x}{:016x}", id.high, id.low);
    format!(
        "{}-{}-{}-{}-{}",
        &hex[..8],
        &hex[8..12],
        &hex[12..16],
        &hex[16..20],
        &hex[20..]
    )
}

register_plugin!(BlueMapPlugin);
