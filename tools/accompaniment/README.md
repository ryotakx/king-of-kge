# 在电脑生成伴奏

King of Kge 可以在设备上生成伴奏。也可以在电脑上运行 `generate_kim.py`，将 Mel-Band RoFormer Kim 生成的伴奏与本地原曲一起导入。

安装 Python 3.11+ 和 [uv](https://docs.astral.sh/uv/)。从项目根目录运行以下命令，将输入和输出改为自己的目录。输出目录须尚未创建。第一次运行会下载 Python 包和模型权重。

```sh
uv run --with melband-roformer-infer --with torch --with numpy --with scipy \
  --with soundfile --with pyyaml --with ml-collections --with mutagen \
  --with requests --with requests-toolbelt \
  python tools/accompaniment/generate_kim.py ./songs --output ./kareoke-export
```

每首成功处理的歌曲会输出原曲、同名的 `.instrumental.flac`，以及输入中存在的同名 `.lrc`。在 King of Kge 中把这些文件一起导入即可。处理 `.ncm` 还需要通过 `--ncmc` 指定本机 [ncmc](https://github.com/magic-akari/ncmc) 可执行程序。已有 Kim 权重和配置时，可用 `--checkpoint` 和 `--config` 一起指定。更多选项见脚本的 `--help`。
