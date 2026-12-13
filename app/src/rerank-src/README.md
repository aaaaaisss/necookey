# rerank-src

APK に入れない元の表（2026-12-13）。端末は `main/assets` の NKT1（`SortedKeyTable`、無圧縮で mmap）を読む。

- `dep_cue/dep_cue.tsv` → `assets/dep_cue/dep_cue.nkt`（`DependencyCue.buildTable`）
- `topic_vec/words.txt` + `vec.i8` → `assets/topic_vec/topic.nkt`（`TopicCue.buildTable`）

表を差し替えたら `NK_WRITE_NKT=1` で `RerankTableFormatTest` を走らせて `.nkt` を書き直す（同じテストが、アセットが元の表と 1 バイトも違わないことを確かめる）。
出典・ライセンスはアセット側の NOTICE.txt。
