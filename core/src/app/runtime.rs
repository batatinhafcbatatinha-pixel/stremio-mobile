//! The stremio-core runtime: started once, then actions in, events out.

use std::path::PathBuf;
use std::sync::{OnceLock, RwLock};

use futures::{future, StreamExt, TryFutureExt};
use serde::Deserialize;
use stremio_core::constants::{
    CONTENT_SETTINGS_STORAGE_KEY, DISMISSED_EVENTS_STORAGE_KEY, LIBRARY_RECENT_STORAGE_KEY,
    LIBRARY_STORAGE_KEY, NOTIFICATIONS_STORAGE_KEY, PROFILE_STORAGE_KEY, REMOTE_CONFIG_STORAGE_KEY,
    SEARCH_HISTORY_STORAGE_KEY, STREAMING_SERVER_URLS_STORAGE_KEY, STREAMS_STORAGE_KEY,
    STREAM_PRESETS_STORAGE_KEY,
};
use stremio_core::runtime::msg::Action;
use stremio_core::runtime::{Env, Runtime, RuntimeAction, RuntimeEvent};
use stremio_core::types::{
    content_settings::ContentSettingsBucket, events::DismissedEventsBucket, library::LibraryBucket,
    notifications::NotificationsBucket, profile::Profile, remote_config::RemoteConfigBucket,
    search_history::SearchHistoryBucket, server_urls::ServerUrlsBucket,
    stream_presets::StreamPresetsBucket, streams::StreamsBucket,
};

use super::env::{self, AndroidEnv, TOKIO};
use super::model::{AppModel, AppModelField};
use super::{log, view};

type AppRuntime = Runtime<AndroidEnv, AppModel>;

static RUNTIME: RwLock<Option<AppRuntime>> = RwLock::new(None);
static LISTENER: OnceLock<Box<dyn Fn(String) + Send + Sync>> = OnceLock::new();

/// Where events go (Kotlin); set before `init`.
pub fn set_listener(listener: impl Fn(String) + Send + Sync + 'static) {
    let _ = LISTENER.set(Box::new(listener));
}

fn emit(json: String) {
    if let Some(listener) = LISTENER.get() {
        listener(json);
    }
}

/// Starts the runtime with the storage in `data_dir`. Err with the reason.
pub fn init(data_dir: PathBuf) -> Result<(), String> {
    if RUNTIME.read().map(|r| r.is_some()).unwrap_or(false) {
        return Ok(());
    }
    AndroidEnv::set_storage_dir(data_dir);
    TOKIO.block_on(async {
        env::init().await.map_err(|e| format!("storage migration: {e:?}"))?;
        let (
            profile,
            recent_bucket,
            other_bucket,
            streams,
            content_settings,
            stream_presets,
            server_urls,
            notifications,
            search_history,
            dismissed_events,
            remote_config,
        ) = futures::try_join!(
            AndroidEnv::get_storage::<Profile>(PROFILE_STORAGE_KEY),
            AndroidEnv::get_storage::<LibraryBucket>(LIBRARY_RECENT_STORAGE_KEY),
            AndroidEnv::get_storage::<LibraryBucket>(LIBRARY_STORAGE_KEY),
            AndroidEnv::get_storage::<StreamsBucket>(STREAMS_STORAGE_KEY),
            AndroidEnv::get_storage::<ContentSettingsBucket>(CONTENT_SETTINGS_STORAGE_KEY),
            AndroidEnv::get_storage::<StreamPresetsBucket>(STREAM_PRESETS_STORAGE_KEY),
            AndroidEnv::get_storage::<ServerUrlsBucket>(STREAMING_SERVER_URLS_STORAGE_KEY),
            AndroidEnv::get_storage::<NotificationsBucket>(NOTIFICATIONS_STORAGE_KEY),
            AndroidEnv::get_storage::<SearchHistoryBucket>(SEARCH_HISTORY_STORAGE_KEY),
            AndroidEnv::get_storage::<DismissedEventsBucket>(DISMISSED_EVENTS_STORAGE_KEY),
            AndroidEnv::get_storage::<RemoteConfigBucket>(REMOTE_CONFIG_STORAGE_KEY)
                .or_else(|_| future::ok(None)),
        )
        .map_err(|e| format!("storage read: {e:?}"))?;

        let profile = profile.unwrap_or_default();
        let uid = profile.uid();
        let mut library = LibraryBucket::new(uid.clone(), vec![]);
        if let Some(bucket) = recent_bucket {
            library.merge_bucket(bucket);
        }
        if let Some(bucket) = other_bucket {
            library.merge_bucket(bucket);
        }
        let (model, effects) = AppModel::new(
            profile,
            library,
            streams.unwrap_or_else(|| StreamsBucket::new(uid.clone())),
            content_settings
                .filter(|bucket| bucket.uid == uid)
                .unwrap_or_else(|| ContentSettingsBucket::new(uid.clone())),
            stream_presets.unwrap_or_else(|| StreamPresetsBucket::new(uid.clone())),
            server_urls.unwrap_or_else(|| ServerUrlsBucket::new::<AndroidEnv>(uid.clone())),
            notifications.unwrap_or_else(|| NotificationsBucket::new::<AndroidEnv>(uid.clone(), vec![])),
            search_history.unwrap_or_else(|| SearchHistoryBucket::new(uid.clone())),
            dismissed_events.unwrap_or_else(|| DismissedEventsBucket::new(uid.clone())),
            remote_config,
        );
        let (runtime, rx) = AppRuntime::new(model, effects.into_iter().collect(), 1000);
        *RUNTIME.write().map_err(|_| "runtime lock".to_owned())? = Some(runtime);
        TOKIO.spawn(rx.for_each(|event| {
            let json = match &event {
                RuntimeEvent::NewState(fields, ..) => serde_json::json!({ "name": "NewState", "args": fields }),
                RuntimeEvent::CoreEvent(core_event) => {
                    serde_json::json!({ "name": "CoreEvent", "args": core_event })
                }
            };
            let text = json.to_string();
            log(&format!("event {}", super::loggable(json, 200)));
            emit(text);
            future::ready(())
        }));
        log("runtime ready");
        Ok(())
    })
}

#[derive(Deserialize)]
struct DispatchRequest {
    #[serde(default)]
    field: Option<AppModelField>,
    action: Action,
}

/// `{"field": "board" | null, "action": {...}}` -> the runtime. Err with the reason.
pub fn dispatch(json: &str) -> Result<(), String> {
    match serde_json::from_str::<serde_json::Value>(json) {
        Ok(value) => log(&format!("dispatch {}", super::loggable(value, 200))),
        Err(_) => log("dispatch (not JSON)"),
    }
    let request: DispatchRequest = serde_json::from_str(json).map_err(|e| format!("bad action: {e}"))?;
    with_runtime(|runtime| {
        runtime.dispatch(RuntimeAction {
            field: request.field,
            action: request.action,
        })
    })
}

pub fn dispatch_action(field: Option<AppModelField>, action: Action) -> Result<(), String> {
    with_runtime(|runtime| runtime.dispatch(RuntimeAction { field, action }))
}

/// The view of one model (`"board"`, `"meta_details"`...) as JSON.
pub fn state(field: &str) -> Result<String, String> {
    let field: AppModelField =
        serde_json::from_value(serde_json::Value::String(field.to_owned())).map_err(|e| format!("bad field: {e}"))?;
    let guard = RUNTIME.read().map_err(|_| "runtime lock".to_owned())?;
    let runtime = guard.as_ref().ok_or("runtime not started")?;
    let model = runtime.model().map_err(|_| "model lock".to_owned())?;
    Ok(view::serialize(&model, &field).to_string())
}

/// Runs `f` on the model (for views that need more than one field).
pub fn with_model<T>(f: impl FnOnce(&AppModel) -> T) -> Result<T, String> {
    let guard = RUNTIME.read().map_err(|_| "runtime lock".to_owned())?;
    let runtime = guard.as_ref().ok_or("runtime not started")?;
    let model = runtime.model().map_err(|_| "model lock".to_owned())?;
    Ok(f(&model))
}

/// Loads the player with the details page's stream at (group, index); the
/// player view then has its URL. Err with the reason.
pub fn play(group: usize, index: usize) -> Result<(), String> {
    use stremio_core::models::player::Selected;
    use stremio_core::runtime::msg::ActionLoad;
    use stremio_core::types::addon::{ResourcePath, ResourceRequest};

    let selected = with_model(|model| {
        let (stream, stream_request) = view::stream_at(model, group, index)?;
        let meta_request = model
            .meta_details
            .meta_items
            .iter()
            .find(|item| matches!(item.content, Some(stremio_core::models::common::Loadable::Ready(_))))
            .or_else(|| model.meta_details.meta_items.first())
            .map(|item| item.request.clone());
        let subtitles_path = stream_request.as_ref().map(|request: &ResourceRequest| {
            ResourcePath::without_extra("subtitles", &request.path.r#type, &request.path.id)
        });
        Some(Selected {
            stream,
            stream_request,
            meta_request,
            subtitles_path,
        })
    })?
    .ok_or("no such stream")?;
    dispatch_action(
        Some(AppModelField::Player),
        Action::Load(ActionLoad::Player(Box::new(selected))),
    )
}

/// Plays the next episode with the stream the core picked for it (the same
/// addon and source as now). Err with the reason.
pub fn play_next() -> Result<(), String> {
    use stremio_core::models::player::Selected;
    use stremio_core::runtime::msg::ActionLoad;
    use stremio_core::types::addon::{ResourcePath, ResourceRequest};

    let selected = with_model(|model| {
        let player = &model.player;
        let current = player.selected.as_ref()?;
        let stream = player.next_stream.clone()?;
        let video = player.next_video.as_ref()?;
        let r#type = current.meta_request.as_ref().map(|r| r.path.r#type.clone())?;
        Some(Selected {
            stream,
            stream_request: current.stream_request.as_ref().map(|request| ResourceRequest {
                base: request.base.clone(),
                path: ResourcePath::without_extra("stream", &r#type, &video.id),
            }),
            meta_request: current.meta_request.clone(),
            subtitles_path: Some(ResourcePath::without_extra("subtitles", &r#type, &video.id)),
        })
    })?
    .ok_or("no next episode")?;
    dispatch_action(
        Some(AppModelField::Player),
        Action::Load(ActionLoad::Player(Box::new(selected))),
    )
}

/// Installs an addon that the community list or the "install by link" page has
/// loaded. Err with the reason.
pub fn install_addon(transport_url: &str) -> Result<(), String> {
    use stremio_core::models::common::Loadable;
    use stremio_core::runtime::msg::ActionCtx;

    let addon = with_model(|model| {
        let by_link = model.addon_details.remote_addon.iter().filter_map(|remote| match &remote.content {
            Loadable::Ready(addon) => Some(addon),
            _ => None,
        });
        let listed = model.remote_addons.catalog.iter().filter_map(|page| match &page.content {
            Some(Loadable::Ready(addons)) => Some(addons),
            _ => None,
        });
        by_link.chain(listed.flatten()).find(|addon| addon.transport_url.as_str() == transport_url).cloned()
    })?
    .ok_or("no such addon")?;
    dispatch_action(None, Action::Ctx(ActionCtx::InstallAddon(addon)))
}

/// Removes an addon from the account. Err with the reason.
pub fn remove_addon(transport_url: &str) -> Result<(), String> {
    use stremio_core::runtime::msg::ActionCtx;

    let addon = with_model(|model| {
        model.ctx.profile.addons.iter().find(|addon| addon.transport_url.as_str() == transport_url).cloned()
    })?
    .ok_or("no such addon")?;
    dispatch_action(None, Action::Ctx(ActionCtx::UninstallAddon(addon)))
}

fn with_runtime(f: impl FnOnce(&AppRuntime)) -> Result<(), String> {
    let guard = RUNTIME.read().map_err(|_| "runtime lock".to_owned())?;
    let runtime = guard.as_ref().ok_or("runtime not started")?;
    f(runtime);
    Ok(())
}
