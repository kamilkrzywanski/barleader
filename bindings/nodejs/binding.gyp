{
  "targets": [{
    "target_name": "barleader",
    "sources": ["bridge.cc"],
    "include_dirs": ["node_modules/node-addon-api", "runtimes/<(rid)/native"],
    "defines": ["NAPI_VERSION=8", "NAPI_CPP_EXCEPTIONS"],
    "cflags_cc!": ["-fno-exceptions"],
    "msvs_settings": {"VCCLCompilerTool": {"ExceptionHandling": 1}},
    "xcode_settings": {
      "GCC_ENABLE_CPP_EXCEPTIONS": "YES",
      "MACOSX_DEPLOYMENT_TARGET": "15.0",
      "LD_RUNPATH_SEARCH_PATHS": ["@loader_path"]
    },
    "conditions": [
      ["OS=='linux'", {
        "libraries": ["-L<(module_root_dir)/runtimes/<(rid)/native", "-lbarleader"],
        "ldflags": ["-Wl,-rpath,'$$ORIGIN'"]
      }],
      ["OS=='mac'", {"libraries": ["<(module_root_dir)/runtimes/<(rid)/native/libbarleader.dylib"]}],
      ["OS=='win'", {"libraries": ["<(module_root_dir)/runtimes/<(rid)/native/barleader.lib"]}]
    ]
  }]
}
