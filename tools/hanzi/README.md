# 认字页数据来源与许可证

生成脚本 `gen-hanzi.mjs` 把两份第三方数据合成 `assets/hanzi/<码点>.json`
（好 → `597d.json`，用码点是为了避开非 ASCII 文件名的坑；**不进仓库**，构建时生成，
见根目录 `build.sh`）。

| 内容 | 来源 | 许可证 |
| --- | --- | --- |
| 笔顺图形（`strokes` 路径 + `medians` 中线） | [makemeahanzi](https://github.com/skishore/makemeahanzi) `graphics.txt` | Arphic Public License（衍生自 Arphic PL KaitiM GB / UKai 字体） |
| 拼音（带声调） | [makemeahanzi](https://github.com/skishore/makemeahanzi) `dictionary.txt` 的首选读音；该字查不到或没标调时退回 cnchar | Arphic Public License（字典部分为 LGPL，见下） |
| 笔画名称 | [cnchar](https://github.com/theajack/cnchar) + `cnchar-order` | MIT |

拼音曾经只用 cnchar，但它那份是全读音表，`spell(ch,'tone','low')` 挑出来的常常不是
课堂读音：雨→yù、沙→shà、跑→páo、主→zhù、令→líng（应为 yǔ/shā/pǎo/zhǔ/lìng），
全库 6811 字里中招 469 个。`dictionary.txt` 和笔顺图形同属 makemeahanzi、同一个
缓存目录，改用它之后这些一律按权威表纠正；只有多音字「长」在脚本的
`PINYIN_OVERRIDE` 里手动定成 cháng（权威表给的是 zhǎng，字表里考的是「长短」）。

## 为什么选这两家

- `graphics.txt` 是笔顺图形数据的 canonical 出处（9000+ 字），仓库里有明确的 COPYING：
  图形数据按 Arphic Public License 可自由再分发/修改；拼音字典部分走 LGPL。
- `cnchar` 是 MIT、3.1k star、长期维护，笔画名称用的是官方笔画字母表
  （`cnchar.order.dict.strokeTable`），比拿中线几何去猜「横折钩」准得多。
- **hanzi-writer-data 没有**：它仓库根目录没有 LICENSE（GitHub API 报 license: none），
  按机主规则（无 LICENSE = 保留所有权利）不引用；数据本身就用它的上游 makemeahanzi。

## 重新生成

```bash
# 数据源（约 33MB）缓存在 ~/.cache/tvguard-hanzi/，只下一次
mkdir -p ~/.cache/tvguard-hanzi && cd ~/.cache/tvguard-hanzi
curl -sLO https://raw.githubusercontent.com/skishore/makemeahanzi/master/graphics.txt
curl -sLO https://raw.githubusercontent.com/skishore/makemeahanzi/master/dictionary.txt
npm i --registry=https://registry.npmmirror.com cnchar cnchar-order

cd <tv_boot_guard>
node tools/hanzi/gen-hanzi.mjs              # 字库 + 常用字（默认，体积小）
node tools/hanzi/gen-hanzi.mjs --all        # 全部 9000+ 字（体积大）
```
