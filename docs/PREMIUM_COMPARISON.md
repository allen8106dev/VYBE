# Can VYBE replace Spotify or YouTube Music?

Android listener feature review, 20 December 2026. This covers public product features, including some available to free users. Plan, region, device and staged rollouts affect availability. It cannot account for every experiment. In particular, check [Spotify India plan quality](https://support.spotify.com/in-en/article/audio-quality/) before assuming a benefit applies to every subscription.

**For streaming on a phone**, VYBE already has search, queue editing, shuffle, repeat, autoplay, likes, local and YouTube playlist management, history, lyrics, a sleep timer, notification controls, voice commands and an optional wake phrase. The main reasons to keep another player are offline listening, reliable album editions, discovery beyond familiar artists and playback across devices.

## What to try in this build

1. Like or play two different songs by one artist. Home shows an artist mix with artwork. Tap the artwork to play it. Channel names ending in VEVO or “- Topic” are grouped with the artist where possible. A label channel can still combine unrelated artists.
2. From Search, enter an artist and release title, then tap **Find album playlists**. Or choose **Find albums** under an artist mix. Check the publisher before playing. Results include fan uploads. Play in order, queue the songs or save a local playlist. The preview reads the first 50 entries, skips unavailable items and removes duplicate video IDs. Saving stores references. Audio still needs internet.
3. Refresh Home recommendations to rotate among up to six artists ranked by recent and liked songs. The first request can be dominated by one artist. Other artists enter as their previous discovery results become available. The ranking spreads artists across the first few positions and excludes known songs from Home suggestions.
4. In a song menu choose **Open in YouTube Music**. If the official app offers Download for that item and account, use it there. Offline copies stay in that app.

## What remains and how to close it

| Listening task | Spotify | YouTube Music | VYBE gap and practical implementation |
|---|---|---|---|
| Offline library | Download albums and playlists on supported plans | Manual and smart downloads | No offline catalog. Start with Android's file picker, persisted file access and a Media3 local player. Add downloads only for media with explicit offline rights. |
| Automatic downloads | Offline listening and cached selections | Smart downloads refresh music | For licensed sources, add Wi-Fi and charging constraints, storage ceiling, expiry checks, pinned items and removal. |
| Ad-free playback | Paid music entitlement | Paid music entitlement | Browser playback has no guarantee. Use an entitled provider or directly licensed catalog. Google API authorization alone grants neither benefit. |
| Background listening | Native playback | Background and audio-only modes | VYBE has a retained browser and session controls. Verify process recovery, focus, calls, Bluetooth and screen-off on target phones. Review provider restrictions before distribution. |
| Quality and data use | Quality tiers including lossless on eligible plans | Streaming and download quality, song/video switch | Browser controls delivery. Expose quality only where the provider supports it. For owned files show actual codec and bitrate. |
| Transitions | Gapless, crossfade, Automix and playlist mixing | Continuous listening | No sample-accurate transitions. Start with gapless Media3 playback for owned files, then test fades, normalization, EQ and clipping. |
| Albums and singles | Release pages, editions and discographies | Albums, singles, videos and alternate versions | Public playlists are approximate. Add MusicBrainz release groups, artist IDs, dates, disc and track order, artwork rights checks and a review screen for uncertain matches. |
| Artist pages | Popular songs, releases, artist information and events | Artist channels, releases, performances and subscriptions | Local artist mixes only cover known tracks. Resolve channel and artist identities separately, add follow controls and a release feed. |
| Search | Lyrics, genres, year, playlists, profiles and more | Songs, artists, videos, albums, playlists and samples | Song, channel and album-playlist search. Add local full-text indexing, spelling aliases and filters for language, version and release year. Lyrics search needs a permitted index. |
| Personal mixes | Discover Weekly, Release Radar, Daily Mix and artist or mood mixes | Personalized mixes, radio, discovery and new releases | Current ranking uses likes and recent songs. Add completion, repeat, skip and dislike feedback, plus genuinely new candidates. See evaluation below. |
| Radio and discovery controls | Radio, Smart Shuffle and DJ features | Custom radio, tuning and Samples | Add multi-artist seeds, familiarity and variety sliders, hide song, mute artist and a visible reason for each suggestion. Use authorized previews for samples. |
| Editorial and AI discovery | Curated playlists, DJ and prompt-based tools on eligible plans | Curated shelves and conversational discovery where available | Start with structured mood, tempo and decade filters. Add curated sources with permission. Require explicit opt-in before sending history to an external model. |
| Charts and releases | Regional charts and release notifications | Charts, trending and new videos | Current fallback uses popular music videos. Add region selection, dated snapshots and opt-in release alerts. |
| Library organization | Saved albums, pins, folders and local files | Library, uploads and device files | Add album bookmarks with edition IDs, pins, folder membership, file import and duplicate resolution. Cloud uploads need private storage and quotas. |
| Playlist editing | Collaboration, custom covers and recommendations | Collaborative playlists and sharing | Local and YouTube CRUD already exist. Add artwork customization and suggestion previews. Shared editing requires identities, permissions and conflict handling. |
| Migration and sync | Account library and device continuity | Google account library and history | Local likes, history and queue are device-specific. Import user-exported lists with match review, then add opt-in sync, export, deletion and account separation. |
| Social listening | Jam, Blend, profiles and friend activity | Shared playlists and social discovery | Sharing links works. A group queue needs invitations, moderation, a host clock and independent playback rights for each listener. |
| Other devices | Connect, cars, speakers, desktop, TV and watches | Cast, Android Auto, TV and Wear OS | Phone media controls cover basic transport. Build a browsable MediaLibraryService for supported sources, then test Auto and watch clients. Cast requires compatible media URLs and rights. |
| Lyrics and credits | Synced lyrics, sharing and credits | Lyrics, credits and video variants | VYBE has lyrics support. Add a licensed fallback, timing correction, writers, performers and language metadata. |
| Listening summaries | Wrapped and listening statistics | Recap | Store opt-in listening duration and daily counts locally. Current recent-song rows cannot reconstruct past listening minutes. |
| Spoken content | Podcasts, video shows and eligible audiobook catalogs | Podcasts and uploads | Add RSS subscriptions, bookmarks, chapters, speed and resume. Commercial audiobook catalogs need separate rights. |
| Artist extras | Events, merch, fan experiences and DJ integrations | Videos, live performances and artist channels | Link to verified artist pages and permitted event data. Commercial integrations require provider partnerships. |
| Privacy and family | Private listening, explicit controls, family options | Restricted Mode and supervised experiences | History clearing exists. Add private sessions, taste exclusions, explicit metadata and profile isolation. A filter alone cannot guarantee child-safe content. |

## Offline and account boundaries

[YouTube developer policies](https://developers.google.com/youtube/terms/developer-policies) restrict downloading, caching and offline playback of YouTube audiovisual content without approval. They also restrict background playback and separating audio. Review the existing browser player against these restrictions before shipping. [YouTube Music offline help](https://support.google.com/youtubemusic/answer/6313535?hl=en) describes the official offline entitlement and periodic reconnection. A streaming subscription does not supply VYBE with reusable audio files.

The current queue accepts YouTube IDs only. For personal files, add a distinct local source and stable media ID, store the content URI separately, migrate Room, and route local items through a Media3 player under one transport controller. Test airplane mode, reboot, revoked file access, missing files and transitions between sources. Keep offline availability separate from playlist membership.

Google access tokens remain in memory. VYBE uses [Android authorization](https://developer.android.com/identity/authorization) to restore a grant and renew a rejected credential once. A network failure leaves the connection available for retry. Explicit disconnect opts out of silent restoration. Revocation, account removal or a required consent prompt still need user action. This handles Data API access separately from browser cookies.

## How to measure better recommendations

1. Record impressions, skips, completions, saves and explicit feedback locally with timestamps and a clear-history control. Distinguish a skipped song from a playback failure.
2. Build candidate pools from favorite artists, similar artists, new releases, local library and regional exploration. Match recordings by stable metadata where possible. Preserve meaningful live, remix and language variants.
3. Compare against the existing artist search on a chronological holdout. Track saves and completions per impression, early skips, distinct artists in the first ten, repeated recordings and unavailable tracks. Review separately for new listeners and multilingual libraries.
4. Ship changes only after listening tests and measurement. Spotify and YouTube Music have proprietary catalog and audience signals. No equivalence has been demonstrated.

## Product references

Spotify documents [Premium benefits](https://support.spotify.com/us/article/your-premium-benefits/), [personalized playlists](https://support.spotify.com/us/article/find-playlists/), [search](https://support.spotify.com/us/article/search/) and [transitions](https://support.spotify.com/cg-en/article/tracks-transitions/). Google documents [Premium benefits](https://support.google.com/youtubemusic/answer/9266556?hl=en), [personalization](https://support.google.com/youtubemusic/answer/6313542), [uploads](https://support.google.com/youtubemusic/answer/9716522?hl=en), [Recap](https://support.google.com/youtubemusic/answer/11418178?hl=en) and [device support](https://support.google.com/youtubemusic/answer/9231765?hl=en). VYBE uses YouTube [search](https://developers.google.com/youtube/data/v3/docs/search/list) and [playlist items](https://developers.google.com/youtube/data/v3/docs/playlistItems/list) for album discovery.
