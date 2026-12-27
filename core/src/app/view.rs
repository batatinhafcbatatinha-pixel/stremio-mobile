//! Lean JSON for the screens: only what they draw, so Kotlin decodes little.

use serde_json::{json, Value};
use stremio_core::deep_links::StreamDeepLinks;
use stremio_core::models::common::{Loadable, ResourceLoadable};
use stremio_core::models::ctx::Ctx;
use stremio_core::types::addon::Descriptor;
use stremio_core::types::resource::{MetaItem, MetaItemPreview, PosterShape, Stream, StreamSource};
use url::Url;

use super::env::is_addon_disabled;
use super::model::{AppModel, AppModelField};

pub fn serialize(model: &AppModel, field: &AppModelField) -> Value {
    match field {
        AppModelField::Ctx => ctx(model),
        AppModelField::Board => catalogs(&model.board.catalogs, &model.ctx),
        AppModelField::Search => catalogs(&model.search.catalogs, &model.ctx),
        AppModelField::ContinueWatchingPreview => continue_watching(model),
        AppModelField::MetaDetails => meta_details(model),
        AppModelField::Player => player(model),
        AppModelField::StreamingServer => json!({
            "baseUrl": model.streaming_server.base_url.as_ref().map(Url::as_str),
            "ready": matches!(model.streaming_server.settings, Loadable::Ready(_)),
            "settings": match &model.streaming_server.settings {
                Loadable::Ready(settings) => Some(settings),
                _ => None,
            },
        }),
        AppModelField::Library => json!({
            "items": model.library.catalog.iter().map(|item| json!({
                "id": item.id, "type": item.r#type, "name": item.name,
                "poster": item.poster.as_ref().map(Url::as_str),
                "shape": shape(&item.poster_shape),
                "progress": item.progress(),
            })).collect::<Vec<_>>(),
            // Everything the core keeps (removed and watched-only titles too),
            // with watch time: statistics and recommendations.
            "history": model.ctx.library.items.values().map(|item| json!({
                "id": item.id, "type": item.r#type, "name": item.name,
                "poster": item.poster.as_ref().map(Url::as_str),
                "removed": item.removed, "temp": item.temp,
                "overallTimeWatched": item.state.overall_time_watched,
                "timesWatched": item.state.times_watched,
                "flaggedWatched": item.state.flagged_watched,
                "lastWatched": item.state.last_watched.map(|d| d.to_rfc3339()),
            })).collect::<Vec<_>>(),
        }),
        AppModelField::Discover => discover(model),
        AppModelField::InstalledAddons => json!({
            "addons": model.ctx.profile.addons.iter().map(|item| addon(item, model)).collect::<Vec<_>>(),
        }),
        AppModelField::RemoteAddons => remote_addons(model),
        AppModelField::AddonDetails => {
            let remote = model.addon_details.remote_addon.as_ref();
            json!({
                "url": remote.map(|remote| remote.transport_url.as_str()),
                "state": loadable_state(&remote.map(|remote| remote.content.clone())),
                "addon": match remote.map(|remote| &remote.content) {
                    Some(Loadable::Ready(item)) => Some(addon(item, model)),
                    _ => None,
                },
            })
        }
        AppModelField::AuthLink => {
            let link = &model.auth_link;
            let code = match &link.code {
                Some(Loadable::Ready(code)) => Some(code),
                _ => None,
            };
            json!({
                "state": loadable_state(&link.code),
                "code": code.map(|c| &c.code),
                "link": code.map(|c| &c.link),
                "qrcode": code.map(|c| &c.qrcode),
                "authKey": match &link.data {
                    Some(Loadable::Ready(data)) => Some(&data.auth_key),
                    _ => None,
                },
            })
        }
        _ => Value::Null,
    }
}

fn shape(shape: &PosterShape) -> &'static str {
    match shape {
        PosterShape::Square => "square",
        PosterShape::Landscape => "landscape",
        _ => "poster",
    }
}

fn loadable_state<T, E>(content: &Option<Loadable<T, E>>) -> &'static str {
    match content {
        None => "idle",
        Some(Loadable::Loading) => "loading",
        Some(Loadable::Ready(_)) => "ready",
        Some(Loadable::Err(_)) => "error",
    }
}

fn preview(item: &MetaItemPreview) -> Value {
    json!({
        "id": item.id,
        "type": item.r#type,
        "name": item.name,
        "poster": item.poster.as_ref().map(Url::as_str),
        "shape": shape(&item.poster_shape),
    })
}

/// Discover: what can be picked (type, catalog, genre, each with the request
/// that picks it) and the loaded items, with what the local filters need.
fn discover(model: &AppModel) -> Value {
    let d = &model.discover;
    let in_library = |id: &str| model.ctx.library.items.get(id).map(|item| !item.removed && !item.temp).unwrap_or(false);
    let watched = |id: &str| model.ctx.library.items.get(id).map(|item| item.state.times_watched > 0 || item.state.flagged_watched > 0).unwrap_or(false);
    let items: Vec<Value> = d
        .catalog
        .iter()
        .filter_map(|page| match &page.content {
            Some(Loadable::Ready(items)) => Some(items.iter().map(|item| {
                let rating = item.links.iter().find(|link| link.category.eq_ignore_ascii_case("imdb")).map(|link| link.name.clone());
                json!({
                    "id": item.id, "type": item.r#type, "name": item.name,
                    "poster": item.poster.as_ref().map(Url::as_str),
                    "shape": shape(&item.poster_shape),
                    "releaseInfo": item.release_info, "runtime": item.runtime, "rating": rating,
                    "inLibrary": in_library(&item.id), "watched": watched(&item.id),
                })
            })),
            _ => None,
        })
        .flatten()
        .collect();
    let state = d.catalog.last().map(|page| loadable_state(&page.content)).unwrap_or("idle");
    json!({
        "types": d.selectable.types.iter().map(|t| json!({"label": t.r#type, "selected": t.selected, "request": t.request})).collect::<Vec<_>>(),
        "catalogs": d.selectable.catalogs.iter().filter(|c| !is_addon_disabled(c.request.base.as_str())).map(|c| json!({
            "label": c.catalog, "addon": addon_name(&c.request.base, &model.ctx), "selected": c.selected, "request": c.request,
        })).collect::<Vec<_>>(),
        "genres": d.selectable.extra.iter().find(|e| e.name == "genre").map(|e| e.options.iter().map(|o| json!({
            "label": o.value, "selected": o.selected, "request": o.request,
        })).collect::<Vec<_>>()).unwrap_or_default(),
        "items": items,
        "state": state,
        "hasMore": d.selectable.next_page.is_some(),
    })
}

fn addon(addon: &Descriptor, model: &AppModel) -> Value {
    let manifest = &addon.manifest;
    json!({
        "id": manifest.id, "name": manifest.name, "version": manifest.version.to_string(),
        "description": manifest.description,
        "logo": manifest.logo.as_ref().map(Url::as_str),
        "types": manifest.types,
        "transportUrl": addon.transport_url.as_str(),
        "protected": addon.flags.protected,
        "configurable": manifest.behavior_hints.configurable,
        "needsConfiguration": manifest.behavior_hints.configuration_required,
        "installed": model.ctx.profile.addons.iter().any(|installed| installed.transport_url == addon.transport_url),
    })
}

/// The addons one can install, from Stremio's own list.
fn remote_addons(model: &AppModel) -> Value {
    let remote = &model.remote_addons;
    let addons: Vec<Value> = remote
        .catalog
        .iter()
        .filter_map(|page| match &page.content {
            Some(Loadable::Ready(addons)) => Some(addons.iter().map(|item| addon(item, model))),
            _ => None,
        })
        .flatten()
        .collect();
    json!({
        "types": remote.selectable.types.iter().map(|t| json!({"label": t.r#type, "selected": t.selected, "request": t.request})).collect::<Vec<_>>(),
        "addons": addons,
        "state": remote.catalog.last().map(|page| loadable_state(&page.content)).unwrap_or("idle"),
    })
}

fn ctx(model: &AppModel) -> Value {
    let profile = &model.ctx.profile;
    let settings = &profile.settings;
    json!({
        "user": profile.auth.as_ref().map(|auth| json!({
            "id": auth.user.id,
            "email": auth.user.email,
            "avatar": auth.user.avatar,
        })),
        "settings": {
            "interfaceLanguage": settings.interface_language,
            "subtitlesLanguage": settings.subtitles_language,
            "subtitlesSize": settings.subtitles_size,
            "audioLanguage": settings.audio_language,
            "bingeWatching": settings.binge_watching,
            "seekTimeDuration": settings.seek_time_duration,
            "streamingServerUrl": settings.streaming_server_url.as_str(),
        },
        // Everything, for UpdateSettings (it takes the whole object).
        "settingsAll": settings,
    })
}

/// The name a catalog shows: "Popular - Movie", from the addon's manifest.
fn catalog_title(page: &ResourceLoadable<Vec<MetaItemPreview>>, ctx: &Ctx) -> String {
    let path = &page.request.path;
    let addon = ctx
        .profile
        .addons
        .iter()
        .find(|addon| addon.transport_url.as_str().trim_end_matches("manifest.json") == page.request.base.as_str().trim_end_matches("manifest.json"));
    let name = addon
        .and_then(|addon| {
            addon
                .manifest
                .catalogs
                .iter()
                .find(|catalog| catalog.id == path.id && catalog.r#type == path.r#type)
                .and_then(|catalog| catalog.name.clone())
        })
        .unwrap_or_else(|| path.id.clone());
    let mut kind = path.r#type.clone();
    if let Some(first) = kind.get_mut(0..1) {
        first.make_ascii_uppercase();
    }
    format!("{name} - {kind}")
}

fn catalogs(catalogs: &[Vec<ResourceLoadable<Vec<MetaItemPreview>>>], ctx: &Ctx) -> Value {
    let rows = catalogs
        .iter()
        .filter_map(|pages| pages.first().map(|first| (first, pages)))
        .filter(|(first, _)| !matches!(first.content, Some(Loadable::Err(_))) && !is_addon_disabled(first.request.base.as_str()))
        .map(|(first, pages)| {
            let items: Vec<Value> = pages
                .iter()
                .filter_map(|page| match &page.content {
                    Some(Loadable::Ready(items)) => Some(items.iter().map(preview)),
                    _ => None,
                })
                .flatten()
                .collect();
            json!({
                "key": format!("{}|{}|{}", first.request.base, first.request.path.r#type, first.request.path.id),
                "title": catalog_title(first, ctx),
                "type": first.request.path.r#type,
                "state": loadable_state(&first.content),
                "items": items,
            })
        })
        .collect::<Vec<_>>();
    json!({ "catalogs": rows })
}

fn continue_watching(model: &AppModel) -> Value {
    json!({
        "items": model.continue_watching_preview.items.iter().map(|item| {
            let library_item = &item.library_item;
            json!({
                "id": library_item.id,
                "type": library_item.r#type,
                "name": library_item.name,
                "poster": library_item.poster.as_ref().map(Url::as_str),
                "shape": shape(&library_item.poster_shape),
                "progress": library_item.progress(),
                "videoId": library_item.state.video_id,
                "notifications": item.notifications,
            })
        }).collect::<Vec<_>>(),
    })
}

fn meta_view(item: &MetaItem) -> Value {
    let preview = &item.preview;
    let links = |category: &str| -> Vec<&str> {
        preview
            .links
            .iter()
            .filter(|link| link.category.eq_ignore_ascii_case(category))
            .map(|link| link.name.as_str())
            .collect()
    };
    let imdb = preview
        .links
        .iter()
        .find(|link| link.category == "imdb")
        .map(|link| link.name.as_str());
    json!({
        "id": preview.id,
        "type": preview.r#type,
        "name": preview.name,
        "poster": preview.poster.as_ref().map(Url::as_str),
        "background": preview.background.as_ref().map(Url::as_str),
        "logo": preview.logo.as_ref().map(Url::as_str),
        "description": preview.description,
        "releaseInfo": preview.release_info,
        "runtime": preview.runtime,
        "imdbRating": imdb,
        "genres": links("Genres"),
        "cast": links("Cast"),
        "directors": links("Directors"),
        "writers": links("Writers"),
        "videos": item.videos.iter().map(|video| json!({
            "id": video.id,
            "title": video.title,
            "season": video.series_info.as_ref().map(|s| s.season),
            "episode": video.series_info.as_ref().map(|s| s.episode),
            "released": video.released.map(|d| d.to_rfc3339()),
            "thumbnail": video.thumbnail,
            "overview": video.overview,
        })).collect::<Vec<_>>(),
    })
}

fn addon_name(base: &Url, ctx: &Ctx) -> String {
    ctx.profile
        .addons
        .iter()
        .find(|addon| addon.transport_url.as_str().trim_end_matches("manifest.json") == base.as_str().trim_end_matches("manifest.json"))
        .map(|addon| addon.manifest.name.clone())
        .unwrap_or_else(|| base.host_str().unwrap_or_default().to_owned())
}

/// The torrent's hash, to count its seeders (seeders.rs).
fn info_hash(stream: &Stream) -> Option<String> {
    match &stream.source {
        StreamSource::Torrent { info_hash, .. } => Some(info_hash.iter().map(|byte| format!("{byte:02x}")).collect()),
        _ => None,
    }
}

/// "92 min", "1h 32min", "2h", "92": in milliseconds.
fn runtime_ms(runtime: &str) -> Option<u64> {
    let (mut minutes, mut number, mut hours) = (0, String::new(), false);
    for c in runtime.chars().chain([' ']) {
        match c {
            '0'..='9' => number.push(c),
            'h' | 'H' if !number.is_empty() => {
                minutes += number.parse::<u64>().ok()? * 60;
                number.clear();
                hours = true;
            }
            'm' | 'M' if !number.is_empty() => {
                minutes += number.parse::<u64>().ok()?;
                number.clear();
                break;
            }
            _ => {}
        }
    }
    if !hours && minutes == 0 {
        minutes = number.parse().ok()?;
    }
    (minutes > 0).then_some(minutes * 60_000)
}

/// What is left of a video not open yet, to say when it ends: its length as
/// played before, or else the addon's `runtime`, from where it stopped (unless
/// it was at the end). `played`: its offset and duration.
fn remaining_ms(played: Option<(u64, u64)>, runtime: Option<u64>) -> Option<u64> {
    let (offset, duration) = played.unwrap_or_default();
    let length = if duration > 0 { duration } else { runtime? };
    Some(if offset < length / 100 * 95 { length - offset } else { length })
}

fn stream(stream: &Stream, model: &AppModel) -> Value {
    let links = StreamDeepLinks::from((
        stream,
        model.streaming_server.base_url.as_ref(),
        &model.ctx.profile.settings,
    ));
    let kind = match &stream.source {
        StreamSource::Url { .. } => "url",
        StreamSource::Torrent { .. } => "torrent",
        StreamSource::YouTube { .. } => "youtube",
        StreamSource::External { .. } => "external",
        _ => "other",
    };
    json!({
        "name": stream.name,
        "description": stream.description,
        "kind": kind,
        "url": links.external_player.streaming,
        "infoHash": info_hash(stream),
        "externalUrl": links.external_player.web.as_ref().map(Url::as_str),
    })
}

fn meta_details(model: &AppModel) -> Value {
    let details = &model.meta_details;
    let meta = details
        .meta_items
        .iter()
        .find_map(|item| match &item.content {
            Some(Loadable::Ready(meta)) => Some(meta),
            _ => None,
        });
    let meta_state = if meta.is_some() {
        "ready"
    } else if details.meta_items.iter().all(|item| matches!(item.content, Some(Loadable::Err(_)))) && !details.meta_items.is_empty() {
        "error"
    } else {
        "loading"
    };
    let groups = details
        .meta_streams
        .iter()
        .chain(details.streams.iter())
        .map(|group| {
            // Turned off: listed without sources, or the page would wait for them.
            if is_addon_disabled(group.request.base.as_str()) {
                return json!({ "addon": "", "state": "off", "streams": [] });
            }
            json!({
                "addon": addon_name(&group.request.base, &model.ctx),
                "state": loadable_state(&group.content),
                "streams": match &group.content {
                    Some(Loadable::Ready(streams)) => streams.iter().map(|s| stream(s, model)).collect::<Vec<_>>(),
                    _ => vec![],
                },
            })
        })
        .collect::<Vec<_>>();
    let video = details.selected.as_ref().and_then(|s| s.stream_path.as_ref()).map(|p| p.id.as_str());
    let played = details
        .library_item
        .as_ref()
        .map(|item| &item.state)
        .filter(|state| state.video_id.is_none() || state.video_id.as_deref() == video)
        .map(|state| (state.time_offset, state.duration));
    let runtime = meta.and_then(|meta| meta.preview.runtime.as_deref()).and_then(runtime_ms);
    json!({
        "remaining": video.and_then(|_| remaining_ms(played, runtime)),
        "metaState": meta_state,
        "meta": meta.map(meta_view),
        "selectedVideoId": details.selected.as_ref().and_then(|s| s.stream_path.as_ref()).map(|p| p.id.clone()),
        "inLibrary": details.library_item.as_ref().map(|item| !item.removed && !item.temp).unwrap_or(false),
        "streamGroups": groups,
    })
}

fn player(model: &AppModel) -> Value {
    let player = &model.player;
    let Some(selected) = player.selected.as_ref() else {
        return Value::Null;
    };
    let item = player.library_item.as_ref();
    json!({
        "stream": stream(&selected.stream, model),
        "title": player.meta_item.as_ref().and_then(|m| match &m.content {
            Some(Loadable::Ready(meta)) => Some(meta.preview.name.clone()),
            _ => None,
        }),
        "timeOffset": item.map(|i| i.state.time_offset),
        "videoId": item.and_then(|i| i.state.video_id.clone()),
        "nextVideo": player.next_video.as_ref().map(|v| json!({"id": v.id, "title": v.title})),
        // The next episode's stream, already picked by the core (binge watching).
        "hasNextStream": player.next_stream.is_some(),
        // Intro / credits from Stremio's API, when it knows them (milliseconds).
        "introOutro": player.intro_outro,
        // "origin": the addon's name, the provider the subtitles menu groups by.
        "subtitles": player.subtitles.iter().filter_map(|group| match &group.content {
            Some(Loadable::Ready(subs)) => {
                let origin = addon_name(&group.request.base, &model.ctx);
                Some(subs.iter().map(move |s| json!({
                    "id": s.id, "lang": s.lang, "url": s.url.as_str(), "origin": origin,
                })))
            }
            _ => None,
        }).flatten().collect::<Vec<_>>(),
    })
}

/// The stream at (group, index) in the details page, with what the player needs to load it.
pub fn stream_at(model: &AppModel, group: usize, index: usize) -> Option<(Stream, Option<stremio_core::types::addon::ResourceRequest>)> {
    let details = &model.meta_details;
    let group = details.meta_streams.iter().chain(details.streams.iter()).nth(group)?;
    match &group.content {
        Some(Loadable::Ready(streams)) => streams.get(index).map(|s| (s.clone(), Some(group.request.clone()))),
        _ => None,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn runtimes() {
        assert_eq!(runtime_ms("92 min"), Some(92 * 60_000));
        assert_eq!(runtime_ms("1h 32min"), Some(92 * 60_000));
        assert_eq!(runtime_ms("2h"), Some(120 * 60_000));
        assert_eq!(runtime_ms("92"), Some(92 * 60_000));
        assert_eq!(runtime_ms("N/A"), None);
    }

    #[test]
    fn what_is_left() {
        assert_eq!(remaining_ms(None, None), None);
        assert_eq!(remaining_ms(None, Some(100_000)), Some(100_000));
        assert_eq!(remaining_ms(Some((40_000, 200_000)), Some(100_000)), Some(160_000));
        assert_eq!(remaining_ms(Some((40_000, 0)), Some(100_000)), Some(60_000));
        assert_eq!(remaining_ms(Some((199_000, 200_000)), None), Some(200_000)); // watched: from the start
    }
}
