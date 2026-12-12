# SayIn L1 punctuation model

`punc-l1.int8.onnx` inserts ，。？ into final speech transcripts. It is a MiniRBT-H256
(https://huggingface.co/hfl/minirbt-h256, Apache-2.0) token classifier fine-tuned for SayIn with
knowledge distillation from FireRedPunc (https://huggingface.co/FireRedTeam/FireRedPunc, Apache-2.0)
on KdConv (Apache-2.0), Common Voice sentence text (CC0-1.0) and generated command phrases, then
exported to ONNX and dynamically quantized to INT8.

`vocab.txt` is the unchanged MiniRBT-H256 WordPiece vocabulary; its SHA-256 is stored in the model
metadata (`sayin.punc.vocab_sha256`) together with the label order, input limits and decode bias.

Both files are licensed under the Apache License 2.0 (see `LICENSE`). Training code: `Model-Training/punc_v2/l1.py`.
