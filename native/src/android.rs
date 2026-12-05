use jni::{
    EnvUnowned,
    objects::{JObject, JString},
};

#[jni::jni_mangle("io.github.futpib.iroh_adb.NativeBridge")]
pub fn initVerifier<'local>(
    mut env: EnvUnowned<'local>,
    _this: JObject<'local>,
    context: JObject<'local>,
) {
    env.with_env(|env| rustls_platform_verifier::android::init_with_env(env, context))
        .resolve::<jni::errors::ThrowRuntimeExAndDefault>();
}

#[jni::jni_mangle("io.github.futpib.iroh_adb.NativeBridge")]
pub fn request<'local>(
    mut env: EnvUnowned<'local>,
    _this: JObject<'local>,
    input: JString<'local>,
) -> JString<'local> {
    env.with_env(|env| {
        let text = input.try_to_string(env)?;
        env.new_string(super::native_request(&text))
    })
    .resolve::<jni::errors::ThrowRuntimeExAndDefault>()
}
