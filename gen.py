import sys
import torch
from diffusers import StableDiffusionPipeline

# Примусовий вивід тексту для Java
sys.stdout.reconfigure(encoding='utf-8')

print("PYTHON: Full precision float32 start...", flush=True)

# Отримуємо промпт і шлях для збереження
try:
    prompt = sys.argv[1]
    output_path = sys.argv[2]
except IndexError:
    print("PYTHON_ERROR: Not enough arguments provided!", flush=True)
    sys.exit(1)

model_id = "runwayml/stable-diffusion-v1-5"

# --- THE FIX: Full Precision float32 (SLOOW but correct math) ---
# Ми повністю переходимо на float32. Оскільки у Java log було попередження
# про deprecated `torch_dtype`, ми використовуємо правильний синтаксис: `dtype`
print("PYTHON: Loading model in full float32 (SLOWEST mode)...", flush=True)
pipe = StableDiffusionPipeline.from_pretrained(
    model_id,
    dtype=torch.float32,  # <--- Це прибере чорний екран, але дуже повільно
    use_safetensors=True,
    safety_checker=None,
    requires_safety_checker=False
)

# ⚠️ THE MOST AGGRESSIVE MEMORY SAVING (Required for 4GB/float32) ⚠️
# Нам потрібен найпотужніший режим економії, sequentially_cpu_offload,
# бо інакше 4GB відеопам'яті просто вибухнуть від float32.
# Це основна причина, чому це буде генеруватися дуууже довго.
print("PYTHON: Enabling Sequental CPU Offload (Aggressive memory saver)...", flush=True)
pipe.enable_sequential_cpu_offload()

print(f"PYTHON: Generating image for prompt: '{prompt}'...", flush=True)

# Генерація
# num_inference_steps=20 - зменшимо трохи кроки, щоб хоч якось прискорити процес
image = pipe(prompt, num_inference_steps=20).images[0]

print("PYTHON: Saving file...", flush=True)
image.save(output_path)

print("Done", flush=True)