"""最小 ComfyUI 桩：让 comfyui-workbench 脱离 ComfyUI 单独跑回归。

只实现 comfyui-workbench 真正用到的那几个接口；数据目录固定到 selftest/.sandbox。
"""
import os

HERE = os.path.dirname(os.path.abspath(__file__))
BASE = os.environ.get("WB_TEST_HOME") or os.path.join(os.path.dirname(HERE), ".sandbox")
USER = os.path.join(BASE, "user")
OUT = os.path.join(BASE, "output")
INP = os.path.join(BASE, "input")
MODELS = os.path.join(BASE, "models")
for path in (USER, OUT, INP, MODELS):
    os.makedirs(path, exist_ok=True)

models_dir = MODELS
folder_names_and_paths = {"checkpoints": ([MODELS], [".safetensors"])}


def get_user_directory():
    return USER


def get_output_directory():
    return OUT


def get_input_directory():
    return INP


def get_directory_by_type(kind):
    return INP if kind == "input" else OUT


def get_filename_list(name):
    return []


def get_folder_paths(name):
    return [MODELS]


def get_annotated_filepath(name, directory=None):
    return name
