// SPDX-License-Identifier: Apache-2.0
#include <napi.h>
#include <barleader.h>
#include <exception>
#include <vector>

namespace {
struct Context {
    bl_context *handle = nullptr;
    ~Context() { if (handle) bl_v1_destroy(handle); }
};

void check(Napi::Env env, int status) {
    if (status == BL_INVALID) throw Napi::TypeError::New(env, "Invalid input, barcode format or options");
    if (status == BL_TOO_LARGE) throw Napi::RangeError::New(env, "Rendered image exceeds 32 megapixels");
    if (status < 0) throw Napi::Error::New(env, "Native Barleader operation failed");
}

struct Hit {
    std::string format, text;
    std::vector<uint8_t> raw;
    int angle;
    double confidence;
    std::vector<double> xy;
};

struct Result {
    std::vector<Hit> hits;
    std::vector<uint8_t> image;
    int width = 0, height = 0;
    bool failed = false;
};

// GraalVM owns each input pointer until callback return. No exception or JS
// call crosses that boundary. Convert the owned copies to JS after the call.
void accept(void *user, const char *name, const char *text, int length, const uint8_t *raw,
            int size, int angle, double confidence, const double *xy, int points) noexcept {
    auto &out = *static_cast<Result *>(user);
    try {
        out.hits.push_back({name, std::string(text, length), {raw, raw + size},
                            angle, confidence, {xy, xy + 2 * points}});
    } catch (...) { out.failed = true; }
}

void save(void *user, const uint8_t *pixels, int width, int height) noexcept {
    auto &out = *static_cast<Result *>(user);
    try {
        out.image.assign(pixels, pixels + width * height);
        out.width = width;
        out.height = height;
    } catch (...) { out.failed = true; }
}

Napi::Value read(const Napi::CallbackInfo &args) {
    auto env = args.Env();
    auto job = args[0].As<Napi::Object>();
    auto pixels = job.Get("data").As<Napi::Uint8Array>();
    int width = job.Get("width").As<Napi::Number>().Int32Value();
    int height = job.Get("height").As<Napi::Number>().Int32Value();
    auto format = job.Get("filter").As<Napi::String>().Utf8Value();
    Result out;
    check(env, bl_v1_read(env.GetInstanceData<Context>()->handle, pixels.Data(), pixels.ByteLength(),
          width, height, width, job.Get("code").As<Napi::Number>().Int32Value(),
          job.Get("findAll").As<Napi::Boolean>().Value(), job.Get("timeoutMs").As<Napi::Number>().Int32Value(),
          format.c_str(), accept, &out));
    if (out.failed) throw Napi::Error::New(env, "Failed to copy barcode");
    auto hits = Napi::Array::New(env, out.hits.size());
    uint32_t i = 0;
    for (const auto &hit : out.hits) {
        auto obj = Napi::Object::New(env);
        obj.Set("format", hit.format);
        obj.Set("text", hit.text);
        obj.Set("raw", Napi::Buffer<uint8_t>::Copy(env, hit.raw.data(), hit.raw.size()));
        obj.Set("orientation", hit.angle);
        obj.Set("confidence", hit.confidence);
        auto points = Napi::Array::New(env, hit.xy.size() / 2);
        for (uint32_t j = 0; j < hit.xy.size(); j += 2) {
            auto pair = Napi::Array::New(env, 2);
            pair.Set(0u, hit.xy[j]);
            pair.Set(1u, hit.xy[j + 1]);
            points.Set(j / 2, pair);
        }
        obj.Set("corners", points);
        hits.Set(i++, obj);
    }
    return hits;
}

Napi::Value write(const Napi::CallbackInfo &args) {
    auto env = args.Env();
    auto job = args[0].As<Napi::Object>();
    auto format = job.Get("format").As<Napi::String>().Utf8Value();
    auto text = job.Get("text").As<Napi::String>().Utf8Value();
    Result out;
    check(env, bl_v1_write(env.GetInstanceData<Context>()->handle, format.c_str(), text.data(), text.size(),
                           job.Get("scale").As<Napi::Number>().Int32Value(), save, &out));
    if (out.failed) throw Napi::Error::New(env, "Failed to copy image");
    auto image = Napi::Object::New(env);
    image.Set("pixels", Napi::Buffer<uint8_t>::Copy(env, out.image.data(), out.image.size()));
    image.Set("width", out.width);
    image.Set("height", out.height);
    return image;
}

Napi::Object init(Napi::Env env, Napi::Object exports) {
    if (bl_abi_version() != BL_ABI_VERSION) throw Napi::Error::New(env, "Barleader ABI mismatch");
    auto context = new Context;
    env.SetInstanceData(context);
    check(env, bl_v1_create(&context->handle));
    exports.Set("read", Napi::Function::New(env, read));
    exports.Set("write", Napi::Function::New(env, write));
    return exports;
}
}
NODE_API_MODULE(barleader, init)
