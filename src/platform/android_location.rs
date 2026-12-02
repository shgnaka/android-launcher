use super::{intent, service, AndroidPlatform};
use crate::weather::Location;
use anyhow::{bail, Context, Result};
use jni::{
    objects::{JObject, JValue},
    JNIEnv,
};
use std::time::{Duration, Instant};

const COARSE: &str = "android.permission.ACCESS_COARSE_LOCATION";
const FLAG_MUTABLE: i32 = 0x0200_0000;
const FLAG_CANCEL_CURRENT: i32 = 0x1000_0000;

pub(super) fn current(platform: &AndroidPlatform) -> Result<Location> {
    if !platform.jni(has_permission)? {
        platform.on_main(|env, activity, _| {
            let permission = env.new_string(COARSE)?;
            let permissions = env.new_object_array(1, "java/lang/String", permission)?;
            env.call_method(
                activity,
                "requestPermissions",
                "([Ljava/lang/String;I)V",
                &[JValue::Object(&permissions), JValue::Int(421)],
            )?;
            Ok(())
        })?;
        let deadline = Instant::now() + Duration::from_secs(30);
        while !platform.jni(has_permission)? {
            if Instant::now() >= deadline {
                bail!("位置情報の許可を確認できません。Android のアプリ設定で許可してください。");
            }
            std::thread::sleep(Duration::from_millis(250));
        }
    }

    let providers = platform.jni(|env, activity| {
        let manager = service(env, activity, "location")?;
        if !env
            .call_method(&manager, "isLocationEnabled", "()Z", &[])?
            .z()?
        {
            bail!("Android の位置情報をオンにしてください。");
        }
        let enabled = env
            .call_method(
                &manager,
                "getProviders",
                "(Z)Ljava/util/List;",
                &[JValue::Bool(1)],
            )?
            .l()?;
        let size = env.call_method(&enabled, "size", "()I", &[])?.i()?;
        (0..size)
            .map(|i| {
                let provider = env
                    .call_method(&enabled, "get", "(I)Ljava/lang/Object;", &[JValue::Int(i)])?
                    .l()?;
                Ok(super::java_text(env, &provider)?)
            })
            .collect::<Result<Vec<_>>>()
    })?;

    if let Some(location) = recent_location(platform, &providers, Duration::from_secs(60)) {
        return Ok(location);
    }

    // Request updates to let Android obtain a fresh fix. The foreground worker reads the
    // provider cache, so no broadcast receiver or background delivery is needed.
    let pending = platform.jni(|env, activity| {
        let intent = intent(env, "dev.quiet.launcher.WEATHER_LOCATION")?;
        let package = env
            .call_method(activity, "getPackageName", "()Ljava/lang/String;", &[])?
            .l()?;
        env.call_method(
            &intent,
            "setPackage",
            "(Ljava/lang/String;)Landroid/content/Intent;",
            &[JValue::Object(&package)],
        )?;
        let pending = env
            .call_static_method(
                "android/app/PendingIntent",
                "getBroadcast",
                "(Landroid/content/Context;ILandroid/content/Intent;I)Landroid/app/PendingIntent;",
                &[
                    JValue::Object(activity),
                    JValue::Int(421),
                    JValue::Object(&intent),
                    JValue::Int(FLAG_MUTABLE | FLAG_CANCEL_CURRENT),
                ],
            )?
            .l()?;
        Ok(env.new_global_ref(pending)?)
    })?;
    let result = (|| {
        let mut registered = false;
        for provider in providers.iter().filter(|name| name.as_str() != "passive") {
            let registration = platform.jni(|env, activity| {
                let manager = service(env, activity, "location")?;
                let provider = env.new_string(provider)?;
                env.call_method(
                    &manager,
                    "requestLocationUpdates",
                    "(Ljava/lang/String;JFLandroid/app/PendingIntent;)V",
                    &[
                        JValue::Object(&provider),
                        JValue::Long(1000),
                        JValue::Float(0.0),
                        JValue::Object(pending.as_obj()),
                    ],
                )?;
                Ok(())
            });
            registered |= registration.is_ok();
        }
        if !registered {
            bail!("利用できる位置情報の取得方法が見つかりません。");
        }
        let started = Instant::now();
        while started.elapsed() < Duration::from_secs(15) {
            if let Some(location) = recent_location(platform, &providers, started.elapsed()) {
                return Ok(location);
            }
            std::thread::sleep(Duration::from_millis(500));
        }
        bail!("現在地を取得できませんでした。時間をおいて再試行するか、座標を入力してください。");
    })();
    let cleanup = platform.jni(|env, activity| {
        let manager = service(env, activity, "location")?;
        env.call_method(
            &manager,
            "removeUpdates",
            "(Landroid/app/PendingIntent;)V",
            &[JValue::Object(pending.as_obj())],
        )?;
        Ok(())
    });
    let _ = platform.jni(|env, _| {
        env.call_method(pending.as_obj(), "cancel", "()V", &[])?;
        Ok(())
    });
    let location = result?;
    cleanup.context("位置情報の取得を終了できませんでした")?;
    Ok(location)
}

fn has_permission(env: &mut JNIEnv<'_>, activity: &JObject<'_>) -> Result<bool> {
    let permission = env.new_string(COARSE)?;
    Ok(env
        .call_method(
            activity,
            "checkSelfPermission",
            "(Ljava/lang/String;)I",
            &[JValue::Object(&permission)],
        )?
        .i()?
        == 0)
}

fn recent_location(
    platform: &AndroidPlatform,
    providers: &[String],
    max_age: Duration,
) -> Option<Location> {
    let mut newest = None;
    for provider in providers {
        let fix = platform.jni(|env, activity| {
            let manager = service(env, activity, "location")?;
            let provider = env.new_string(provider)?;
            let fix = env
                .call_method(
                    &manager,
                    "getLastKnownLocation",
                    "(Ljava/lang/String;)Landroid/location/Location;",
                    &[JValue::Object(&provider)],
                )?
                .l()?;
            if fix.is_null() {
                return Ok(None);
            }
            let time = env
                .call_method(&fix, "getElapsedRealtimeNanos", "()J", &[])?
                .j()?;
            let now = env
                .call_static_method("android/os/SystemClock", "elapsedRealtimeNanos", "()J", &[])?
                .j()?;
            if time <= 0 || time > now || (now - time) as u128 > max_age.as_nanos() {
                return Ok(None);
            }
            let location = Location {
                latitude: env.call_method(&fix, "getLatitude", "()D", &[])?.d()?,
                longitude: env.call_method(&fix, "getLongitude", "()D", &[])?.d()?,
            };
            location.validate()?;
            Ok(Some((time, location)))
        });
        // Some providers are unavailable with approximate permission.
        if let Ok(Some((time, location))) = fix {
            if newest.as_ref().is_none_or(|(previous, _)| time > *previous) {
                newest = Some((time, location));
            }
        }
    }
    newest.map(|(_, location)| location)
}
