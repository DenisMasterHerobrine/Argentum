## Argentum

_Now it is time to learn speedrunning at making a cup of coffee before the modpack loads!_

A universal startup accelerator for modpacks. Every launch, a modpack repeats work that grows with the number of mods and changes nothing. Classes parsed and handed back untouched, jars scanned again although they did not change, hundreds of thousands of block states processed on one thread while the other cores wait. Argentum skips that work, keeps its result for the next launch, or spreads it over every core. The game itself works exactly as before.

## Features

- Lets classes that no transformer would change skip the bytecode pipeline, so they are never parsed for nothing.
- Keeps transformed classes and mod scans on disk and reuses them while nothing that decided them has changed.
- Loads the classes the previous launch needed on idle cores before the game asks for them.
- Opens, scans and reads mod jars on all cores, through lock-free memory-mapped access.
- Builds the module graph in milliseconds, where the JDK's resolver takes seconds with a few hundred jars.
- Prepares Mixin's configs, refmaps and target classes on all cores ahead of Mixin.
- Computes block state caches and voxel shapes on all cores, and shapes shared by many blocks only once.
- Loads, parses and bakes models on all cores, and lists resources, reads language files and builds mipmaps in parallel.
- Removes quadratic loops in the event bus, access transformer loading and resource pack lookups.
- Tunes the JVM while the game loads (compiler threads, metaspace, thread priorities) and restores it afterwards.
- Shows the main menu on the next frame instead of holding the loading screen and fading it out.
- Lets you turn every optimization on or off in the config. Fully configurable.
- Works on clients and dedicated servers, alongside ModernFix, FerriteCore, Lithium, Sodium, Iris and Silicium.

## How it stays safe

Argentum only removes work that would have changed nothing, and checks that before relying on it:

- **Loader probes**: the loader component checks the exact loader internals it relies on at startup. If they do not
  match, it turns off the affected features one by one. It is written for FancyModLoader 4.0.x, ModLauncher 11 and Mixin 0.8.7.
- **Complete cache keys**. A cached class is keyed by everything that decided its transformation such its bytes, the plugins and transformers involved, access transformer entries, and the mixins of the class and its supertypes with the jars they come from. Launch plugins, coremods and Mixin extensions Argentum does not know are never cached.
- **Same order**: parallel work hands its results over in the order the game would have produced them. Mod order, registry order and model registration stay the same.

## Configuration

Settings are in two files:

- `config/argentum-launch.toml` is read before anything else loads, on clients and servers. It holds every switch
  below except the three model switches.
- `config/argentum-client.toml` holds the in-game model switches such as `parallel_model_baking`, `parallel_model_loading` and `shared_model_work_once`.

Every switch is on by default except `ordered_dependents` and `verify`. Two more switches are about diagnostics:

- `verify` (default off): check every skipped step, verifies if everything will patch and load correctly.
- `startup_timeline` (default on): record the startup phases and write `logs/argentum-startup.txt`.

## Optimizations

### Class loading (client and server)

- **`dist_cleaner_gate`, `mixin_gate`**: Every class the game loads is parsed into a bytecode tree for NeoForge's dist cleaner and for Mixin (under a global lock), and usually handed back unchanged. Argentum knows ahead which classes carry `@OnlyIn` and which ones a mixin targets, and lets all others pass without parsing. The Mixin gate stays passive when another mod wraps Mixin's transformer in a way Argentum does not understand.
- **`class_cache`, `class_cache_mixin`**: The same classes are parsed, transformed and written back on every launch: all of them when one launch plugin asks for every class, tens of thousands when a coremod rewrites them, and every mixin target. Argentum keeps each result under `.argentum/classes` and returns it without parsing while its key stays the same. Classes changed by mixins are kept only when every Mixin extension and config plugin involved is known (Mixin's own, MixinExtras, MixinSquared, MixinConstraints, Silicium, GA2, FerriteCore, ModernFix, ConditionalMixin).
- **`preload_classes`**: A class is normally read, transformed and defined when a thread first needs it, and that thread waits. Argentum loads the classes the previous launch needed on a few idle cores ahead of time, without initializing them.
- **`prefetch_mixin_classes`, `parallel_mixin_metadata`**: Before the first game class loads, Mixin reads every config, refmap, mixin class and target class on the main thread, searching every mod for each file (several seconds with a few thousand mixins). Argentum reads them on all cores ahead of Mixin and hands each one over once.
- **`mixin_internals_patch`**: Mixin names every instruction it processes by reflecting over all of ASM's opcode
  constants. Argentum remembers the answers.
- **`indexed_access_transformers`, `batched_access_transformers`**: For every class, NeoForge scans every access transformer entry of every mod. Loading the files copies and re-validates all entries loaded so far for each new file, which is quadratic. Argentum looks entries up in an index by class and merges each file into the entries it touches.

### Jars and mod discovery (client and server)

- **`zip_tuning`**: The JDK reads one extra header for every jar entry to get timestamps nobody uses, and on Windows all threads reading one jar queue on a single lock. Argentum skips those reads and maps jars into memory, without a lock. A cold start from a hard disk had spent half a minute in those seeks.
- **`prefetch_jars`**: On a cold start from a hard disk, Argentum reads the jars once in the background. It stops by itself on cached or fast storage.
- **`fast_scan`, `scan_cache`**: FML walks every class of every jar through a union file system twice per launch
  (packages, then annotations), including jar-in-jar mods and Minecraft itself. Argentum scans in one pass straight from the zip directory and caches the result per jar under `.argentum/scan`. A changed jar only rebuilds its own entry, and entries no launch has used for 30 days are removed.
- **`parallel_mod_discovery`, `early_start`, `parallel_jar_in_jar`**: FML opens the jars of the mods folder one after
  another, each inside one global lock. Argentum opens them on all cores while FML is still creating the loading window, and hands them to FML in FML's own order, so the mod order does not change. Nested jars are opened ahead too, and the extra copies of libraries FML does not select are closed.
- **`parallel_mod_metadata`**: FML parses every `mods.toml` twice, and parses them, the access transformers and the manifests Mixin asks for on the main thread. Argentum parses each one once, on the cores that open the jars, and computes each jar's module descriptor there as well. It also loads the JavaScript coremod engine ahead, on a thread of its own.
- **`fast_module_resolution`**: The JDK's module resolver takes time proportional to the cube of the number of mod jars: seconds at 300 jars, tens of seconds beyond. Argentum builds the same module graph directly in milliseconds, and falls back to the JDK for anything unusual.
- **`indexed_module_resources`**: To find a file outside a Java package (mixin refmaps, `META-INF/services` files), the game's class loader asks every mod jar in turn. Argentum indexes the paths of every mod jar once in the background, so jars without the file answer at once and classes are read straight from their jar.

### Game start (client and server)

- **`parallel_vanilla_block_caches`, `parallel_blockstate_cache`**: The collision, occlusion and light caches of every block state (hundreds of thousands in big packs) are computed on one thread. Argentum computes them on all cores, Minecraft's own blocks right after they are created and all others when the block registry is frozen. FerriteCore's de-duplication is replayed in order afterwards, so its result does not change. On those threads, the full-block shape test bypasses vanilla's lock-guarded cache, where they had queued for most of the time.
- **`event_bus_patch`**: NeoForge's event bus keeps a read copy of its listener caches that every new entry throws away, and the next lookup copies the whole map again under a lock. Registering thousands of listeners from all construction threads is therefore quadratic and runs one thread at a time. Lookups now read a concurrent map. Entries are still added under the same lock, in the same order.
- **`parallel_bootstrap_work`**: The data fixers are built and the crash report is preloaded on their own threads while the game bootstraps, instead of on the main thread before it.
- **`fast_shape_joins`**: Joining two voxel shapes goes through three nested levels of callbacks, one call per cell of the result, and mods join thousands of shapes while they are constructed. Argentum joins them with loops over bits, in about a tenth of the time, with the same cells and bounds.
- **`fast_state_definitions`**: Plain loops instead of nested streams that copy a list for every combination of block properties. The states come out in the same order.
- **`shared_block_shapes`**: Every wall, fence, pane and bar joins the shapes of all its side combinations in its
  constructor, a tenth to a fifth of the registry events of a pack with many of them. Argentum computes them once per set of dimensions; later blocks get the same shapes in the same order.
- **`early_window_repair`**: FML's loading window can end silently when it reads FML's config while FML loads it a second time, and the game then crashes when it takes the window over. Argentum sets the window up once more.
- The block state id map is sized once instead of growing from 512 entries while millions of states are added.

### Resources and models (client)

- **`parallel_model_loading`, `parallel_model_baking`, `shared_model_work_once`**: Minecraft parses every block state file and loads and bakes every model on one thread. It also works out the dependencies and parents of a model once for every block state that uses it. Argentum parses and bakes on all cores, after a short warm-up on one thread, and registers the models in registry order on one thread, because other mods' model loading hooks are not thread-safe. A model shared by many states is handled once. With ModernFix's dynamic resources, these switches leave the model pipeline to ModernFix.
- **FerriteCore 7.x**: Its quad de-duplication holds one global lock, which made parallel baking slower than baking on one thread. Argentum replaces that one method with a lock-free equivalent that gives the same result.
- **`parallel_model_parsing`**: With ModernFix's dynamic resources, the additional models mods register are read and parsed on all cores.
- **`indexed_zip_packs`**: A zip resource pack is walked entry by entry for every namespace and path the game asks for. A translation pack covering thousands of mods turns that into minutes of processor time. Argentum answers from a sorted index built once per opened zip.
- **`indexed_mod_packs`**: Every listing from a mod's resources (models, textures, sounds, tags, recipes...) walks that mod's jar through its union file system. Argentum answers from each jar's file list, taken from the zip directory.
- **`parallel_resource_listing`**: Resources are listed one namespace after another on one thread. Argentum asks all namespaces at once and builds the sorted result in one go.
- **`parallel_language_files`**: Several hundred language files are read and parsed on all cores instead of one after another on the render thread. Their entries go in on the same thread, in the same order.
- **`parallel_mip_levels`**: The mip levels of an atlas's sprites are made on all cores instead of in one task.
- **`skip_loading_fade`**: The loading screen stays for a second after loading is done, then fades out over another. Argentum shows the main menu on the next frame, also with Drippy Loading Screen.

### JVM and logging (client and server)

These apply only while the game loads. Afterwards, everything is as it was.

- **`light_jit_while_loading`**: HotSpot starts up to eight optimizing compiler threads (on 16 processors) while every core is already busy with the launch. Argentum keeps it at the compiler threads it has, with lighter compilation until mods are constructed. Nothing is done when the JVM's arguments choose compilers.
- **`large_metaspace_threshold`**: HotSpot looks for classes to unload after the first 21 MB of class data, and loading a large pack meets that threshold a dozen times, each with pauses and a marking of the whole heap. Argentum raises it to 1 GB, unless the JVM's arguments set it.
- **`boost_startup_threads`**: The main, bootstrap and registration threads, which everything else waits for, run at the operating system's highest priority. Low-priority threads run at the normal one, because when they are starved the JVM waits for them whenever it has to stop all threads.
- **`drop_unwritten_log_events`**: NeoForge formats and queues every TRACE message of every mod (FML alone logs one per mod for every event), and the logging thread then drops them. Argentum drops messages no log output would write before they are formatted. Nothing that would reach a log file or the console is lost.
- **`plain_client_console`**: On the client, the console log is printed without setting up an interactive terminal,
  which takes about 1.5 s when a launcher pipes the output. Nothing reads console input on a client. Lines are the
  same, without colors.

## Compatibility

- Requires Minecraft 1.21.1, NeoForge 21.1.255 or a later 21.1.x, and Java 21.
- Install it like any mod by putting into `mods/`. FML loads the jar into the loader's service layer, and the jar registers its mod from inside itself.
- Where another performance mod does the same work its own way, Argentum leaves it to that mod:
  - **ModernFix**: with lazy block state caches (on by default), Argentum does not compute block state caches up front and keeps MoreCulling's reload work on one thread. With dynamic resources (opt-in), it leaves model loading and baking alone. Argentum asks ModernFix which of its patches are active.
  - **Lithium**: its lock-free full-block shape cache replaces Argentum's.
  - **ModernUI**: it replaces Minecraft's font loading, so Drippy Loading Screen's fonts are not shared.
- Removing Argentum leaves only its cache folder `.argentum/` and its config files, which can be deleted.
