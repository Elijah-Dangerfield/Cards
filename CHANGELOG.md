# Changelog

## [0.9.3](https://github.com/Elijah-Dangerfield/Cards/compare/v0.9.2...v0.9.3) (2026-12-22)


### Bug Fixes

* **room:** show the full ALL-IN label on your own seat ([7dd3833](https://github.com/Elijah-Dangerfield/Cards/commit/7dd38339aa02667f083ea3c376638b2a07a7c667))

## [0.9.2](https://github.com/Elijah-Dangerfield/Cards/compare/v0.9.1...v0.9.2) (2026-12-20)


### Bug Fixes

* **billing:** handle Android purchase launches without a pending intent ([6207b78](https://github.com/Elijah-Dangerfield/Cards/commit/6207b7881970def7c5e8e652deff0a4ed4473bdd))
* **ios:** expose the Apple button to accessibility and guide signed-out players ([2844469](https://github.com/Elijah-Dangerfield/Cards/commit/28444698a5138008c6f389b96e65bbdb4454ebaf))
* **onboarding:** keep Apple sign-in retryable after a failed request ([f18da8c](https://github.com/Elijah-Dangerfield/Cards/commit/f18da8c21ea0643eb58fb20732f8537bb8423989))
* **room:** let players buy back into public bot tables after a bust ([020d5a2](https://github.com/Elijah-Dangerfield/Cards/commit/020d5a2d41661a78cf46631d62ee89c34420fc97))
* **rooms:** hide bot games at the daily limit and clarify in-app copy ([e7ffee4](https://github.com/Elijah-Dangerfield/Cards/commit/e7ffee4b0b0bd33c6d53f55136d63511861f9971))

## [0.9.1](https://github.com/Elijah-Dangerfield/Cards/compare/v0.9.0...v0.9.1) (2026-12-13)


### Bug Fixes

* **calendar:** repeat Android standing tables on the right weekday ([9ae388d](https://github.com/Elijah-Dangerfield/Cards/commit/9ae388de69027383baba921fd6d31dab61bb5cc2))
* **home:** mark the feature intro seen only once it's on screen ([7d89dc3](https://github.com/Elijah-Dangerfield/Cards/commit/7d89dc352ef87ecb74bef08eeda951aa00c4f81d))
* **ios:** stop Add to calendar hanging when the editor can't present ([e5ea26e](https://github.com/Elijah-Dangerfield/Cards/commit/e5ea26ed3f4d079d7a333a21560aaa6de95a3935))
* **lobby:** keep standing-table share and calendar off the event loop ([698ad01](https://github.com/Elijah-Dangerfield/Cards/commit/698ad017d676506c2c69200f9efa390bb61eb048))
* **lobby:** load the standing-table detail once on open ([91aefec](https://github.com/Elijah-Dangerfield/Cards/commit/91aefecd37f7bf5b8c3cc6ba5a3c0be1fb5faffd))
* **room:** never crash the table on duplicate seat indices ([ee9d587](https://github.com/Elijah-Dangerfield/Cards/commit/ee9d5878639a0f506dc0dc715c5660f432b5c1f7))
* **rooms:** drop an unreadable standing-table summary instead of the room ([597d8be](https://github.com/Elijah-Dangerfield/Cards/commit/597d8beededc4a7b835b4cb54406535f48606b47))
* **rooms:** report unexpected standing-table failures as unknown ([5f0305e](https://github.com/Elijah-Dangerfield/Cards/commit/5f0305e25d8819af15bf02c39aa41174b17a3527))
* **server:** bound the room code allocator's memory of recent codes ([de0f749](https://github.com/Elijah-Dangerfield/Cards/commit/de0f749aabd401fb9fa754c5034699c7e0a4d8f1))
* **server:** deal the next hand from the room's current members ([b3b3b46](https://github.com/Elijah-Dangerfield/Cards/commit/b3b3b4648f9573882e06c6036a1147d413bec423))
* **server:** harden invite share pages for crawlers and closed tables ([e55d0c8](https://github.com/Elijah-Dangerfield/Cards/commit/e55d0c892cbe07770d59b1f3da8ebfc8918d9d41))
* **server:** keep a standing table's code reserved after its owner leaves ([8dee733](https://github.com/Elijah-Dangerfield/Cards/commit/8dee733f335e014fad9c8775431d1828b41b0ba0))
* **server:** keep joins working through a standing-table lookup blip ([b985b9e](https://github.com/Elijah-Dangerfield/Cards/commit/b985b9e7f82ad96a0c402b19091d6094b2d7bb6f))
* **server:** let seated players back into a closed standing table ([de2a98b](https://github.com/Elijah-Dangerfield/Cards/commit/de2a98b68b8777c7a31196010477b5949fb327d3))
* **server:** reclaim an abandoned room before reopening a standing table ([9dd48b1](https://github.com/Elijah-Dangerfield/Cards/commit/9dd48b119527c59dd8c1d701aafd63f4b53f5939))
* **server:** refresh the live room's table summary on archive ([62f757c](https://github.com/Elijah-Dangerfield/Cards/commit/62f757c8116f665489064f0fea2fa9baad4add8f))
* **server:** reject hidden formatting characters in standing table names ([ceb4820](https://github.com/Elijah-Dangerfield/Cards/commit/ceb48205ee0de95dbed16f43f1481366ba457c25))
* **server:** send clients one seat per index while a corrupted hand plays out ([1ae12aa](https://github.com/Elijah-Dangerfield/Cards/commit/1ae12aabea4f72d3a3baeccba874919f0da5ef1b))
* **server:** sweep abandoned rooms hourly without racing restarts ([155b20b](https://github.com/Elijah-Dangerfield/Cards/commit/155b20b24f4ea496ec143c6a1e7595b020abc5db))
* **telemetry:** stop counting background memory reclaims as crashes ([6c39a5c](https://github.com/Elijah-Dangerfield/Cards/commit/6c39a5ced32aa0c66c6730f70edb9652479c52bb))

## [0.9.0](https://github.com/Elijah-Dangerfield/Cards/compare/v0.8.0...v0.9.0) (2026-11-15)


### Features

* **calendar:** open native weekly event editors ([2e5e7db](https://github.com/Elijah-Dangerfield/Cards/commit/2e5e7dbb6319ce91ca5402b01d30d916aae190b1))
* **home:** introduce standing tables once per device ([5e3ae7f](https://github.com/Elijah-Dangerfield/Cards/commit/5e3ae7f6d70eb0caa3e10147b772bff82e233099))
* **lobby:** add standing-table screens behind the dark flag ([fed1231](https://github.com/Elijah-Dangerfield/Cards/commit/fed1231bf08b6c3db74b43ff4cc4590a31676ab0))
* **observability:** chart weekly standing-table adoption ([f1f6094](https://github.com/Elijah-Dangerfield/Cards/commit/f1f6094efc47edc1011317e5e047a35fd8fcb557))
* **rooms:** add dark standing-table data and invite config ([10fdebd](https://github.com/Elijah-Dangerfield/Cards/commit/10fdebdb5e04c799970d5bf0a9bfb4d4c823267e))
* **server:** add durable standing tables and legacy joins ([255f5bb](https://github.com/Elijah-Dangerfield/Cards/commit/255f5bba705b3fe3de8094f0d07cc686eaaa4eba))
* **telemetry:** monitor standing-table adoption and failures ([df6cea8](https://github.com/Elijah-Dangerfield/Cards/commit/df6cea8d683bad3c35c106deb5d346411cad39fe))
* **telemetry:** record deduplicated navigation route events ([cca4103](https://github.com/Elijah-Dangerfield/Cards/commit/cca4103183fa19ba106b7ca3e803e5966f688871))


### Bug Fixes

* **home:** log feature intros when the sheet is visible ([4608dc2](https://github.com/Elijah-Dangerfield/Cards/commit/4608dc25beb35fcba8b832584b9ee1d4e4a03989))
* **invites:** repair static invite previews and validate codes ([c1ba858](https://github.com/Elijah-Dangerfield/Cards/commit/c1ba858f1a336a220ee0292e7f30e443a941a00a))
* **invites:** serve table previews and weekly calendar links ([7d17a25](https://github.com/Elijah-Dangerfield/Cards/commit/7d17a25720da5b1a3d63161d2d0432af5f01c5ea))
* **lobby:** retain scope for standing-table actions ([67e625f](https://github.com/Elijah-Dangerfield/Cards/commit/67e625f500f67918547fb7b1bd4ea05d89a5e130))
* **observability:** pair alert dashboard links with panels ([02abfc0](https://github.com/Elijah-Dangerfield/Cards/commit/02abfc0454344425f9cc17e176d7c9ad62d4f55d))
* **rooms:** reject stale standing-table list responses ([affc2f8](https://github.com/Elijah-Dangerfield/Cards/commit/affc2f8149839ad569d1beb7afc5afbc596de991))

## [0.8.0](https://github.com/Elijah-Dangerfield/Cards/compare/v0.7.0...v0.8.0) (2026-11-13)


### Features

* **rooms:** share invites as a downcard.app link that works without the app ([dc7da85](https://github.com/Elijah-Dangerfield/Cards/commit/dc7da858c1ac15893a6454bb651742b0bcf2a6b9))


### Bug Fixes

* **bots:** stop a second bot loop from playing a stale decision ([296d307](https://github.com/Elijah-Dangerfield/Cards/commit/296d307af185261b712b38cf869794fca45a41f0))
* **server:** answer an unreadable request body with 400, not a 500 that pages ([9fe9f59](https://github.com/Elijah-Dangerfield/Cards/commit/9fe9f590604756b65ab20085adc3f8f62b75f16a))
* **telemetry:** drop buffered logs older than Loki accepts instead of the whole batch ([1a04c6e](https://github.com/Elijah-Dangerfield/Cards/commit/1a04c6e39349872d449db4a40a303ff7ec65fb49))

## [0.7.0](https://github.com/Elijah-Dangerfield/Cards/compare/v0.6.0...v0.7.0) (2026-10-26)


### Features

* **home:** count how many people see the head-to-head card ([f130cea](https://github.com/Elijah-Dangerfield/Cards/commit/f130cea7cc61ad39e52b07529c0fe01ab4f7083d))
* **server:** report the running build from /_health ([ef76354](https://github.com/Elijah-Dangerfield/Cards/commit/ef763542ac17578f3285654eccbb75a649812f14))


### Bug Fixes

* **billing:** close the purchase funnel so a stuck purchase is visible ([7cc7f5f](https://github.com/Elijah-Dangerfield/Cards/commit/7cc7f5f88d364b72c887c2a0c7f757aa24739d75))
* **ci:** give the stores plain release notes, not the changelog ([e883486](https://github.com/Elijah-Dangerfield/Cards/commit/e8834863c2e776a2e1af7be15289ea974d4b5666))
* **ios:** lower the Release deployment target from 26.1 to 18.2 ([0636ea5](https://github.com/Elijah-Dangerfield/Cards/commit/0636ea59615e82a1ea706c521269a616632553ee))
* **navigation:** show a refused web link in an in-app browser on iOS ([e5761ce](https://github.com/Elijah-Dangerfield/Cards/commit/e5761cedbc46baae9a8ed9b0c99d9deba2c445b9))
* **networking:** treat a 429 as back-pressure, not a failure ([b36d97e](https://github.com/Elijah-Dangerfield/Cards/commit/b36d97ed1e61bdef7d7e0521420fffb5ae71681a))
* **review:** keep the review ask when there is no window to show it in ([ba07d7c](https://github.com/Elijah-Dangerfield/Cards/commit/ba07d7ca5256731e16e7cdcbf56854eb97c11c55))
* **telemetry:** log what Grafana objected to, and cap attribute values ([984c82f](https://github.com/Elijah-Dangerfield/Cards/commit/984c82fced000be6ad0494e4043b9aec812887cd))

## [0.6.0](https://github.com/Elijah-Dangerfield/Cards/compare/v0.5.0...v0.6.0) (2026-10-21)


### Features

* **auth:** offer the stranded account back after a session loss ([7998719](https://github.com/Elijah-Dangerfield/Cards/commit/799871933a069aa59eb4ae3a8068a19c33d5ad7f))
* **home:** put the score against your regular opponent on Home ([12d020b](https://github.com/Elijah-Dangerfield/Cards/commit/12d020bc6d33fd87827675e14a750a5765429a22))
* **identity:** record the stranded account so the healer keeps refusing (AUTH-34) ([a75f90b](https://github.com/Elijah-Dangerfield/Cards/commit/a75f90b1a39fefa6e48ae3fea11edc5cd5fad4b5))
* **identity:** tell the user their account is recoverable after a session loss ([5df1c5f](https://github.com/Elijah-Dangerfield/Cards/commit/5df1c5f3bd3d001dea37c72e6a308bfc8475d707))
* **matchmaking:** offer disclosed bots from the start of a public search ([816e9c5](https://github.com/Elijah-Dangerfield/Cards/commit/816e9c5baca3eded15a6863be11031bc68a00fc6))
* **matchmaking:** stop asking for patience when nobody is online ([1eb6a89](https://github.com/Elijah-Dangerfield/Cards/commit/1eb6a8983954dbdcdabfb5b37e1999f768a2086c))
* **server:** keep a head-to-head record for the people you keep playing ([3660716](https://github.com/Elijah-Dangerfield/Cards/commit/366071662c66b3c2ca314bde10ee069b2a26f1bc))


### Bug Fixes

* **build:** desugar java.time so the app survives API 24 and 25 ([9fc63eb](https://github.com/Elijah-Dangerfield/Cards/commit/9fc63eb8b7c8f5a52f0567a5ae874cffbf112bd2))
* **home:** never reveal the wallet balance as the starter grant (AUTH-33) ([d4eafca](https://github.com/Elijah-Dangerfield/Cards/commit/d4eafca0e52b5a4a6444690efa38489f247d74b5))
* **identity:** dump the departing user across a process boundary (AUTH-33) ([2a2706a](https://github.com/Elijah-Dangerfield/Cards/commit/2a2706a4be569287e9c182be3d770a844f520b60))
* **server:** stop an abandoned socket upgrade paging as a server error ([daec2e7](https://github.com/Elijah-Dangerfield/Cards/commit/daec2e768dfd89800dcdad7a21a05dbba7404ebf))
* **sync:** flush hands, XP and play style during play, not only on the next app open ([438d871](https://github.com/Elijah-Dangerfield/Cards/commit/438d8710ecfb6cd3cedb16ef7e239fee1cfd5b1d))
* **telemetry:** get money-path events out of RAM before the session ends ([a25e350](https://github.com/Elijah-Dangerfield/Cards/commit/a25e3507dfb3a4ded732dbf05755929f2fd0d5c4))
* **telemetry:** keep ApplicationExitInfo out of signatures reachable below API 30 ([d2484d8](https://github.com/Elijah-Dangerfield/Cards/commit/d2484d808520d1882f6238bbdba922a6152247ad))
* the API-level bug that silenced telemetry, and the lint that will not catch the next one ([8257332](https://github.com/Elijah-Dangerfield/Cards/commit/82573322fed2ce54f70b008568a34bbad1a9891b))
* **website:** point store buttons at the live App Store and Play listings ([f3d635f](https://github.com/Elijah-Dangerfield/Cards/commit/f3d635f570e1de7413e3279d9952ab356c739562))

## [0.5.0](https://github.com/Elijah-Dangerfield/Cards/compare/v0.4.0...v0.5.0) (2026-10-02)


### Bug Fixes

* **ci:** stop curl URL-globbing from silently downgrading every iOS release ([765264d](https://github.com/Elijah-Dangerfield/Cards/commit/765264dee8e634018076a8be75be945cf4599676))
* cut 0.5.0 with the showdown winner fix and a working iOS pipeline ([912c223](https://github.com/Elijah-Dangerfield/Cards/commit/912c2237af65836eaa82ea2510a22d7c33d07287))
* **room:** name the real winner when HandEnded goes missing ([ed33a74](https://github.com/Elijah-Dangerfield/Cards/commit/ed33a74c119e369fbb6ba85df06eadaaa5a402c5))


### Miscellaneous Chores

* pin the next release to 0.5.0 ([2f29573](https://github.com/Elijah-Dangerfield/Cards/commit/2f29573d85c6be5e7f5910451e5e6a4f1b7ff7b0))

## [0.4.0](https://github.com/Elijah-Dangerfield/Cards/compare/v0.3.0...v0.4.0) (2026-09-28)


### Features

* **cards:** give the update prompt real store-backed sources (ENG-52) ([9abda0a](https://github.com/Elijah-Dangerfield/Cards/commit/9abda0a85b3e4d6d67bc1747dbc81cde9e16f8a2))
* **telemetry:** capture process importance + memory at previous OOM exit ([#158](https://github.com/Elijah-Dangerfield/Cards/issues/158)) ([6f16a5b](https://github.com/Elijah-Dangerfield/Cards/commit/6f16a5ba480ad981a2ff10bd98f6a033355b0495))


### Bug Fixes

* bot turn freeze, SQLite fallback, and this week's triage ([25d0046](https://github.com/Elijah-Dangerfield/Cards/commit/25d00461f6e893d91bfd4ecb724edd4b2b0ab316))
* identity auth cleanup, OOM exit detail, and the CI timeout writeup ([4752080](https://github.com/Elijah-Dangerfield/Cards/commit/47520805f719dbeb46c70dba860f707536f554f4))
* **server:** give bot actions a per-decision nonce and a stalled-turn watchdog ([5c7668e](https://github.com/Elijah-Dangerfield/Cards/commit/5c7668edd88efe329d430bcf743857d10b361038))
* **storage:** fall back to the platform SQLite driver when libsqliteJni.so is missing (ENG-72) ([81ae90c](https://github.com/Elijah-Dangerfield/Cards/commit/81ae90c45419cf52a7b3198ad8ee490282f8d4af))


### Performance Improvements

* **room:** drive the emote cooldown ticker off LocalClock and prove it stops (ENG-55) ([d934b19](https://github.com/Elijah-Dangerfield/Cards/commit/d934b197021e0986d3c8d1afcd3b2a1971b6a72c))
* **ui:** quantize the odometer's reveal roll too, and test both roll paths (ENG-59) ([371cc83](https://github.com/Elijah-Dangerfield/Cards/commit/371cc83742bce486d6ed5fa116d40e87ee13f7f1))

## [0.3.0](https://github.com/Elijah-Dangerfield/Cards/compare/v0.2.0...v0.3.0) (2026-09-05)


### Features

* **build:** make obfuscated crash reports readable in Sentry ([3e4f2ca](https://github.com/Elijah-Dangerfield/Cards/commit/3e4f2ca882f31ecb61c9524098aa23e1e79ad0c7))
* **build:** turn on R8, and regenerate the baseline profile monthly ([abd133c](https://github.com/Elijah-Dangerfield/Cards/commit/abd133c6104a548b4c4605867243742026cd2280))
* **debug:** surface StrictMode violations in the app, and drop dead screenshot wiring ([9b66d67](https://github.com/Elijah-Dangerfield/Cards/commit/9b66d675e8515ddcd4541f5b9e3fc549db796669))
* **home:** tell players when a newer version is on the store ([43d5e38](https://github.com/Elijah-Dangerfield/Cards/commit/43d5e38d468fc96cec9312bea0093c89f272a3d1))
* **perf:** generate a Baseline Profile from a real user journey ([76d1f02](https://github.com/Elijah-Dangerfield/Cards/commit/76d1f027bd433a290c88f91c02392b19156d6f17))
* **perf:** let the profile generator skip onboarding, and reach the table ([0ece309](https://github.com/Elijah-Dangerfield/Cards/commit/0ece3094416ad82e1c04c9727f356359b4e5ee6e))
* **telemetry:** measure cold-start time and chart it on dc-perf ([b67ade0](https://github.com/Elijah-Dangerfield/Cards/commit/b67ade02b0898484e76f9d85afbaabc3674f1b3c))
* **telemetry:** report real-user jank per screen, and turn on StrictMode ([f8c9895](https://github.com/Elijah-Dangerfield/Cards/commit/f8c9895db2115748ce93908718fbddcadd49b07f))


### Bug Fixes

* **benchmark:** stop the benchmark hook from blocking app launch ([cb521a4](https://github.com/Elijah-Dangerfield/Cards/commit/cb521a4d1d5c243fda073b00d2bb963445a4345e))
* **build:** make the benchmark failure dump actually work ([63517d7](https://github.com/Elijah-Dangerfield/Cards/commit/63517d79a8d947d6febf36eb673efecc621cb51c))
* **build:** put the benchmark failure dump on one line ([85817e3](https://github.com/Elijah-Dangerfield/Cards/commit/85817e323d3f35f53fd7f4d72239167caad023fe))
* **build:** unblock R8, and keep crash output readable ([ce5c993](https://github.com/Elijah-Dangerfield/Cards/commit/ce5c993fe52cdf326d4e6e3e4071f1b6d853ce5e))
* **build:** wait for the action bar, not a Fold button that does not exist ([cb107f7](https://github.com/Elijah-Dangerfield/Cards/commit/cb107f794eb1c750b8af85eaaf6358692a8704f5))
* **navigation:** stop canOpenURL blocking every outbound link on iOS ([101d2a1](https://github.com/Elijah-Dangerfield/Cards/commit/101d2a1f20104279e16f61287053dd6008a160c4))
* **navigation:** stop canOpenURL blocking every outbound link on iOS ([ca77c1a](https://github.com/Elijah-Dangerfield/Cards/commit/ca77c1af475da53881347b8132a7ec19564db6d1))
* **room:** revert the hole-card change, fix the opponent ring instead ([c0e813e](https://github.com/Elijah-Dangerfield/Cards/commit/c0e813ec4a4e08a2a6a6a2df7d02cbc058b992c3))
* **room:** stop a null board card from crashing the play screen ([31afdcc](https://github.com/Elijah-Dangerfield/Cards/commit/31afdcc7ec8b095974731df359fa1b000e074c3d))
* **room:** tap-to-flip stopped working after the first hand ([82e57c4](https://github.com/Elijah-Dangerfield/Cards/commit/82e57c4fad592328619883f29a2a7cfe4142a47d))
* **server:** give each player action its own trace ([ac58b1b](https://github.com/Elijah-Dangerfield/Cards/commit/ac58b1ba54b0ce15a010cb8636f45a30a2c3df49))
* **server:** put equipment sync in a rate-limit bucket that fits its cadence ([550f6c5](https://github.com/Elijah-Dangerfield/Cards/commit/550f6c5d018686ac743e27291747d538a7bc2a9d))
* **ui:** make the animated-state detekt rule run, and clear what it found ([0dcbe48](https://github.com/Elijah-Dangerfield/Cards/commit/0dcbe48d2d2430f39beb47cb93dd4732bc5d0ba1))
* **ui:** stop previews animating forever, behind one shared primitive ([479484f](https://github.com/Elijah-Dangerfield/Cards/commit/479484fc24ab9a2c4a41a5cee4b059bc76593fcc))


### Performance Improvements

* **build:** split the startup profile from the journey profile ([d2d01fe](https://github.com/Elijah-Dangerfield/Cards/commit/d2d01fef77b7ba605b87dd12d724c8f756ca61eb))
* performance sweep, R8, baseline profiles and startup telemetry ([caabef8](https://github.com/Elijah-Dangerfield/Cards/commit/caabef8715d788a05ba03dbb188173b7cfd794bd))
* **room:** defer the hole-card flip reads out of composition too ([054d987](https://github.com/Elijah-Dangerfield/Cards/commit/054d98776e35b6ec64289021461c0af75e4b9f95))
* **room:** finish the ENG-49 sweep — four more composition-scope reads ([d5bc323](https://github.com/Elijah-Dangerfield/Cards/commit/d5bc323c67804bacb040808f69b7675e697e0076))
* **room:** measure Compose skippability instead of assuming it ([4f35611](https://github.com/Elijah-Dangerfield/Cards/commit/4f356112edf938fa30953c7528f6524f002b3026))
* **room:** move the play screen's card animations off the composition phase ([a5a634a](https://github.com/Elijah-Dangerfield/Cards/commit/a5a634a26c4acdc7303c0533577a807d5012d6d4))
* **room:** stop the turn pulse recomposing the whole player area (ENG-49) ([68cfb53](https://github.com/Elijah-Dangerfield/Cards/commit/68cfb53bbb3b9a9197642c505ea429c7bc3b2710))
* **server:** checkpoint room snapshots at hand boundaries ([6213485](https://github.com/Elijah-Dangerfield/Cards/commit/62134850826290f675791e748ed27d80840d7556))
* **server:** checkpoint snapshots at hand boundaries and fix gameplay tracing ([0bf60f3](https://github.com/Elijah-Dangerfield/Cards/commit/0bf60f387a6cd71c21baba1865665e470945d2ad))
* **server:** checkpoint snapshots at hand boundaries and fix the gameplay trace/dashboard blind spots ([d614dd2](https://github.com/Elijah-Dangerfield/Cards/commit/d614dd2988735460cf1b085886a8ee46bd57afa8))
* **ui:** draw the XP rings from the draw phase, not composition ([7b034a0](https://github.com/Elijah-Dangerfield/Cards/commit/7b034a0ff5e714943a9b470bdbf549321d55608f))
* **ui:** quantize rolling numbers so they stop rebuilding text per frame ([2629c52](https://github.com/Elijah-Dangerfield/Cards/commit/2629c52324ac6de57524bf3ff40444473139595d))


### Reverts

* **ui:** put previews back on the JetBrains annotation ([50506c1](https://github.com/Elijah-Dangerfield/Cards/commit/50506c160390b8ec2c099fb3ef9f20f6747ed46d))

## [0.2.0](https://github.com/Elijah-Dangerfield/Cards/compare/v0.1.0...v0.2.0) (2026-09-02)


### Features

* **config:** add founding-member welcome window config + welcomeSeen flag ([b2c6a83](https://github.com/Elijah-Dangerfield/Cards/commit/b2c6a833361f7c097cc0fb8ca27fdd905a451c90))
* founding-member welcome dialog + accumulated develop work ([b88fbc0](https://github.com/Elijah-Dangerfield/Cards/commit/b88fbc078e7e5c7cb7d88e2f237182d75378b90f))
* **home:** open the store listing for reviews instead of the in-app prompt ([461ad43](https://github.com/Elijah-Dangerfield/Cards/commit/461ad43ad9060969ae9ab546a95801feffe2f54b))
* **home:** rework the welcome dialog into a founding-member thank-you ([4dba0db](https://github.com/Elijah-Dangerfield/Cards/commit/4dba0dbf4b30de489c2f5a9e7299b6dedbb73612))
* instrument the starter-grant reveal so a missed reveal is not silent ([1ac61c5](https://github.com/Elijah-Dangerfield/Cards/commit/1ac61c5dada5bcaf80327ba0eb430646aa03f28a))
* **networking:** stop a blocked client from talking to the server (ENG-35) ([e16139f](https://github.com/Elijah-Dangerfield/Cards/commit/e16139f6ad4e58bd458fde9eb52d9820695af9dd))
* **onboarding:** enlarge the Downcard wordmark on the welcome step ([3f6dfb5](https://github.com/Elijah-Dangerfield/Cards/commit/3f6dfb5e772ff71fa8d5baeb74b8c3b8ab127396))
* **server:** stamp signup platform on new profiles (ENG-39) ([78a0494](https://github.com/Elijah-Dangerfield/Cards/commit/78a049481436d56130988936d9146ed9dd3c9b93))
* **shop:** make a store that sells nothing impossible to miss (ENG-43) ([8a2360d](https://github.com/Elijah-Dangerfield/Cards/commit/8a2360da16a03068e5fb53171b17b8bcc219539b))
* signup platform, install facts, and a quieter client ([#143](https://github.com/Elijah-Dangerfield/Cards/issues/143)) ([3779e91](https://github.com/Elijah-Dangerfield/Cards/commit/3779e91900ab8849831e2473cfe45d692066301d))
* **telemetry:** per-run iOS foreground-termination signal (ENG-42) ([d5377f4](https://github.com/Elijah-Dangerfield/Cards/commit/d5377f4afd7626215a868b6e7d3b5af5aacd7fd9))
* **telemetry:** stamp install/device facts on the OTel Resource (ENG-38) ([932ad54](https://github.com/Elijah-Dangerfield/Cards/commit/932ad547abe143706214356f8541e1d9d21b2c6b))


### Bug Fixes

* **auth:** answer a stranded session with a typed 401, not a raw 500 (AUTH-29) ([2cfef3c](https://github.com/Elijah-Dangerfield/Cards/commit/2cfef3cf7ee24605de713e38cb8c0f6f0850a967))
* **auth:** don't destroy a guest session on an unreachable-backend boot (AUTH-30) ([#142](https://github.com/Elijah-Dangerfield/Cards/issues/142)) ([fdf208e](https://github.com/Elijah-Dangerfield/Cards/commit/fdf208e801aa3a8684908957d3d7d219bfcfa084))
* **auth:** only blame the caller's own account for a user FK violation ([329f8dd](https://github.com/Elijah-Dangerfield/Cards/commit/329f8dd3bab00c1d6b71019601618e452a1c3ea1))
* **networking:** a request we refused to send is not a backend outage ([22903ff](https://github.com/Elijah-Dangerfield/Cards/commit/22903ffce6cfd2d96638eade90a6080781f10e94))
* **onboarding:** close the two ways an abandonment marker outlives its run ([90fccf4](https://github.com/Elijah-Dangerfield/Cards/commit/90fccf47bec3bc036a5b293c373b8a228fbbac92))
* **onboarding:** count an abandonment when the user doesn't come back (AUTH-31) ([419629d](https://github.com/Elijah-Dangerfield/Cards/commit/419629dd0ec73cfd9795da5f4f0b71656ce37158))
* **progression:** batch the XP sync write, page the flush (ENG-45) ([c86cb4e](https://github.com/Elijah-Dangerfield/Cards/commit/c86cb4e41a7e6c7267b15619644c521d0a0c184d))
* **progression:** make the XP total update relative and stop the drain hiding failures (ENG-45) ([bb9afca](https://github.com/Elijah-Dangerfield/Cards/commit/bb9afcae8fb27dce6c5fbe0b3ba3d6fe189baaaf))
* **room:** one Rebuy tap sends one rebuy (MP-38) ([c17caa8](https://github.com/Elijah-Dangerfield/Cards/commit/c17caa8226819272c77f5f434f3dc9b3c15d83ef))
* seed onboarding.starterGrant so the reveal shows a number ([307af6e](https://github.com/Elijah-Dangerfield/Cards/commit/307af6e51e86c9a32c1546e45d987abe46109a2d))
* **server:** don't strand mid-hand joiners when an advance is refused ([731dc76](https://github.com/Elijah-Dangerfield/Cards/commit/731dc76df83d69cf10599f3eb400bc8c3612b9e3))
* **server:** let join hydrate a persisted room after a restart ([7cb4645](https://github.com/Elijah-Dangerfield/Cards/commit/7cb464525a0537044cf74d94727db0a28163df97))
* **server:** log and throttle failed admin-token attempts (ENG-41) ([ec0755f](https://github.com/Elijah-Dangerfield/Cards/commit/ec0755f81abf84a527e49842de21b31818805cf8))
* **server:** room join hydration and stranded mid-hand joiners ([29dbf20](https://github.com/Elijah-Dangerfield/Cards/commit/29dbf20fa7f6b1a69bfaf403a4c454cc90ed6650))
* **telemetry:** one classifier decides what counts as an error (ENG-44) ([44f62fa](https://github.com/Elijah-Dangerfield/Cards/commit/44f62fa32d5f3365cbf5847ae1b9ea1bb7879069))
* **telemetry:** stop two install-facts heuristics from deleting real users ([ff18d94](https://github.com/Elijah-Dangerfield/Cards/commit/ff18d943e4ed525eaf949c32857a206e3bcaafa3))
* **test:** pass AdminConfig to installRateLimits in the MP harness ([6674509](https://github.com/Elijah-Dangerfield/Cards/commit/6674509f106839e8a5f90e3ba7a5ecc6e9bc2634))
* **ui:** don't count the initial composition as a recomposition (ENG-42) ([f7b67e1](https://github.com/Elijah-Dangerfield/Cards/commit/f7b67e11825e05cd76444ce0bbb4b8ca326942c1))


### Performance Improvements

* **sync:** batch the play-style and player-stats writes (ENG-47) ([0fa3030](https://github.com/Elijah-Dangerfield/Cards/commit/0fa3030030bc5828e0aa0482c02fa7fb0a894a7f))
* **sync:** batch the play-style and player-stats writes (ENG-47) ([8759af4](https://github.com/Elijah-Dangerfield/Cards/commit/8759af4e81c71992a513be0c4f78ac5c4ab2e7d0))

## 0.1.0 (2026-07-23)


### Miscellaneous Chores

* reset release line to 0.1.0 for first public release ([da153b1](https://github.com/Elijah-Dangerfield/Cards/commit/da153b1e89c6a30c63da4e0b16bfbe78e20efef3))

## Changelog
