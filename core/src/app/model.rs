//! The app's state: the stremio-core models the screens use.

use stremio_core::models::{
    addon_details::AddonDetails,
    catalog_with_filters::CatalogWithFilters,
    catalogs_with_extra::CatalogsWithExtra,
    continue_watching_preview::ContinueWatchingPreview,
    ctx::Ctx,
    installed_addons_with_filters::InstalledAddonsWithFilters,
    library_with_filters::{LibraryWithFilters, NotRemovedFilter},
    link::Link,
    meta_details::MetaDetails,
    player::Player,
    streaming_server::StreamingServer,
};
use stremio_core::runtime::Effects;
use stremio_core::types::{
    addon::Descriptor, api::LinkAuthKey, content_settings::ContentSettingsBucket,
    events::DismissedEventsBucket, library::LibraryBucket, notifications::NotificationsBucket,
    profile::Profile, remote_config::RemoteConfigBucket, resource::MetaItemPreview,
    search_history::SearchHistoryBucket, server_urls::ServerUrlsBucket,
    stream_presets::StreamPresetsBucket, streams::StreamsBucket,
};
use stremio_core::Model;

use super::env::AndroidEnv;

#[derive(Model, Clone)]
#[model(AndroidEnv)]
pub struct AppModel {
    pub ctx: Ctx,
    pub auth_link: Link<LinkAuthKey>,
    pub continue_watching_preview: ContinueWatchingPreview,
    pub board: CatalogsWithExtra,
    pub discover: CatalogWithFilters<MetaItemPreview>,
    pub library: LibraryWithFilters<NotRemovedFilter>,
    pub search: CatalogsWithExtra,
    pub meta_details: MetaDetails,
    pub remote_addons: CatalogWithFilters<Descriptor>,
    pub installed_addons: InstalledAddonsWithFilters,
    pub addon_details: AddonDetails,
    pub streaming_server: StreamingServer,
    pub player: Player,
}

impl AppModel {
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        profile: Profile,
        library: LibraryBucket,
        streams: StreamsBucket,
        content_settings: ContentSettingsBucket,
        stream_presets: StreamPresetsBucket,
        server_urls: ServerUrlsBucket,
        notifications: NotificationsBucket,
        search_history: SearchHistoryBucket,
        dismissed_events: DismissedEventsBucket,
        remote_config: Option<RemoteConfigBucket>,
    ) -> (AppModel, Effects) {
        let (continue_watching_preview, cwp_effects) = ContinueWatchingPreview::new(&library, &notifications);
        let (discover, discover_effects) = CatalogWithFilters::<MetaItemPreview>::new(&profile);
        let (library_, library_effects) = LibraryWithFilters::<NotRemovedFilter>::new(&library, &notifications);
        let (remote_addons, remote_addons_effects) = CatalogWithFilters::<Descriptor>::new(&profile);
        let (installed_addons, installed_addons_effects) = InstalledAddonsWithFilters::new(&profile);
        let (streaming_server, streaming_server_effects) = StreamingServer::new::<AndroidEnv>(&profile);

        let model = AppModel {
            ctx: Ctx::new(
                profile,
                library,
                streams,
                content_settings,
                stream_presets,
                server_urls,
                notifications,
                search_history,
                dismissed_events,
            )
            .with_remote_config::<AndroidEnv>(remote_config),
            auth_link: Default::default(),
            continue_watching_preview,
            board: Default::default(),
            discover,
            library: library_,
            search: Default::default(),
            meta_details: Default::default(),
            remote_addons,
            installed_addons,
            addon_details: Default::default(),
            streaming_server,
            player: Default::default(),
        };
        (
            model,
            cwp_effects
                .join(discover_effects)
                .join(library_effects)
                .join(remote_addons_effects)
                .join(installed_addons_effects)
                .join(streaming_server_effects),
        )
    }
}
