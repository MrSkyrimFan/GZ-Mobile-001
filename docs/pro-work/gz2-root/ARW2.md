# R18 Android15 initial import diagnostic

App 918911fcca7c04ac518da6741f3465339dae2ebe, tree a2c38632c6e0ba527120b9241e0c710ad71db2fd; check 20c935a80cc72062aceac19419a82a60a6c544de, tree baf223c08b23a6e4fa6425b98b8372ba3b1daad6. Root/author/non-author source and runner reviews CLEAR. Published20:08:20UTC, run49381081545/attempt1. Firstdiscovery20:08:26 empty;20:11:32 exactpush binding. Current request clocks and watch are in ARW2_RUN.json. No new Android outcome yet.

Original49368765090 API29 full journey PASS and API35 initial15s wait FAIL are immutable at268d81aebf667d3aba594ee28a9669142966af54. API29 is not replayed. Same15s predicate/storecalls/STALE tolerance; only cached native state, picker-return, existing prepublication hook and guarded failure-only Java stacks added. All later journey assertions/helpers and1,091 other leaves are unchanged. Prepublication timestamp is not acknowledgment; absent frames cannot exclude suspended coroutines. A diagnostic pass does not establish cause/fix of the original failure.

No PR/Standard/whole-row credit. Pro2 alone watches this input; cutoffs21:35/21:49UTC.
