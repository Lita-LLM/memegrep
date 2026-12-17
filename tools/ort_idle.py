"""Compare process CPU time during idle gaps between identical OCR calls.

Run after fetching the ocr pack. This measures a desktop ORT runtime,
not battery consumption or end-to-end Android throughput.
"""
from pathlib import Path
from statistics import mean, median
from time import process_time_ns, sleep

import numpy as np
import onnxruntime as ort


def main():
    model = Path(__file__).resolve().parents[1] / "models/ocr/eslav.onnx"
    data = np.random.default_rng(1).normal(size=(1, 3, 48, 320)).astype(np.float32)
    samples = {0: [], 1: []}
    reference = None
    print("ONNX Runtime", ort.__version__)
    for spinning in (1, 0, 0, 1):
        opts = ort.SessionOptions()
        opts.log_severity_level = 3
        opts.intra_op_num_threads = 4
        opts.inter_op_num_threads = 1
        opts.enable_cpu_mem_arena = False
        for pool in ("intra", "inter"):
            opts.add_session_config_entry(f"session.{pool}_op.allow_spinning", str(spinning))
        session = ort.InferenceSession(str(model), opts, providers=["CPUExecutionProvider"])
        for _ in range(4):
            result = session.run(None, {"x": data})[0]
        if reference is None:
            reference = result
        np.testing.assert_allclose(result, reference, atol=1e-5)
        for _ in range(24):
            session.run(None, {"x": data})
            start = process_time_ns()
            sleep(.1)
            samples[spinning].append((process_time_ns() - start) / 1e6)
        del session

    for spinning, times in samples.items():
        print(f"spin={spinning} n={len(times)} CPU ms per 100 ms gap "
              f"median={median(times):.3f} mean={mean(times):.3f}")


if __name__ == "__main__":
    main()
