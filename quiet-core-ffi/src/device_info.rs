use quiet_launcher::config::Settings;
use quiet_launcher::home::HomeLayout;
use quiet_launcher::runtime::Environment;
use quiet_launcher::usage::{self, ScreenEvent};
use quiet_launcher::weather::{Location, WeatherService};
use std::path::PathBuf;
use std::sync::{Arc, Mutex};

use crate::LauncherError;

static SETTINGS_EDITS: Mutex<()> = Mutex::new(());

#[derive(uniffi::Record)]
pub struct WidgetRegistration {
    pub id: i32,
    pub name: String,
}

#[derive(uniffi::Record)]
pub struct HomePreferences {
    pub favorites: Vec<String>,
    pub font_percent: u16,
    pub dark: bool,
    pub show_weather: bool,
    pub show_usage: bool,
    pub show_media: bool,
}

#[derive(uniffi::Enum)]
pub enum HomeEdit {
    ToggleFavorite { component: String },
    MoveFavorite { component: String, direction: i32 },
    SetFontPercent { percent: u16 },
    SetDark { enabled: bool },
    ShowWeather { enabled: bool },
    ShowUsage { enabled: bool },
    ShowMedia { enabled: bool },
}

#[derive(uniffi::Record)]
pub struct DevicePreferences {
    pub weather_location: String,
    pub usage_last_24h: bool,
    pub show_usage: bool,
    pub show_weather: bool,
    pub show_media: bool,
}

#[derive(uniffi::Record)]
pub struct WeatherSnapshot {
    pub text: Option<String>,
    pub error: Option<String>,
}

#[derive(uniffi::Object)]
pub struct DeviceInfoCore {
    path: PathBuf,
    weather: Mutex<WeatherService>,
}

#[uniffi::export]
impl DeviceInfoCore {
    #[uniffi::constructor]
    pub fn new(settings_path: String) -> Arc<Self> {
        let path = PathBuf::from(settings_path);
        let environment = Environment::default();
        let weather = WeatherService::new(
            environment.weather,
            environment.clock,
            path.with_extension("weather.json"),
            Arc::new(|| {}),
        );
        Arc::new(Self {
            path,
            weather: Mutex::new(weather),
        })
    }

    pub fn home_preferences(&self) -> Result<HomePreferences, LauncherError> {
        let settings = self.settings()?;
        Ok(HomePreferences {
            favorites: settings
                .visible_favorites()
                .into_iter()
                .map(str::to_owned)
                .collect(),
            font_percent: settings.font_percent,
            dark: settings.dark,
            show_weather: settings.show_weather,
            show_usage: settings.show_usage,
            show_media: settings.show_media,
        })
    }

    pub fn edit_home(
        &self,
        edit: HomeEdit,
        available_height: f32,
        installed: Vec<String>,
    ) -> Result<(), LauncherError> {
        let installed: std::collections::HashSet<_> = installed.into_iter().collect();
        let layout = |settings: &Settings| HomeLayout {
            height: available_height,
            font_percent: settings.font_percent,
            favorites: settings
                .visible_favorites()
                .into_iter()
                .filter(|id| installed.contains(*id))
                .count(),
            widgets: settings.widget_ids.len(),
            weather: settings.show_weather,
            usage: settings.show_usage,
            media: settings.show_media,
        };
        self.update_settings(|settings| {
            let previous = layout(settings);
            match edit {
                HomeEdit::ToggleFavorite { component } => {
                    if installed.contains(&component) && !settings.is_hidden(&component) {
                        settings.toggle_favorite(&component);
                    }
                }
                HomeEdit::MoveFavorite {
                    component,
                    direction,
                } => settings.move_visible_favorite(&component, direction),
                HomeEdit::SetFontPercent { percent } => settings.font_percent = percent,
                HomeEdit::SetDark { enabled } => settings.dark = enabled,
                HomeEdit::ShowWeather { enabled } => settings.show_weather = enabled,
                HomeEdit::ShowUsage { enabled } => settings.show_usage = enabled,
                HomeEdit::ShowMedia { enabled } => settings.show_media = enabled,
            }
            let candidate = layout(settings);
            if candidate.required_height() > previous.required_height() && !candidate.fits() {
                return Err(LauncherError::HomeDoesNotFit);
            }
            Ok(())
        })
    }

    pub fn preferences(&self) -> Result<DevicePreferences, LauncherError> {
        let settings = self.settings()?;
        Ok(DevicePreferences {
            weather_location: settings
                .weather_location
                .map(|location| format!("{},{}", location.latitude, location.longitude))
                .unwrap_or_default(),
            usage_last_24h: settings.usage_last_24h,
            show_usage: settings.show_usage,
            show_weather: settings.show_weather,
            show_media: settings.show_media,
        })
    }

    pub fn set_weather_location(&self, value: String) -> Result<(), LauncherError> {
        let location = if value.trim().is_empty() {
            None
        } else {
            Some(Location::parse(&value).map_err(|_| LauncherError::InvalidWeatherLocation)?)
        };
        self.edit_settings(|settings| settings.weather_location = location)
    }

    pub fn set_usage_period(&self, last_24h: bool) -> Result<(), LauncherError> {
        self.edit_settings(|settings| settings.usage_last_24h = last_24h)
    }

    pub fn widgets(&self) -> Result<Vec<WidgetRegistration>, LauncherError> {
        let settings = self.settings()?;
        Ok(settings
            .widget_ids
            .into_iter()
            .map(|id| WidgetRegistration {
                id,
                name: quiet_launcher::model::widget_title(id, &settings.widget_names, None),
            })
            .collect())
    }

    pub fn register_widget(&self, id: i32, name: String) -> Result<(), LauncherError> {
        self.edit_settings(|settings| {
            if !settings.widget_ids.contains(&id) {
                settings.widget_ids.push(id);
            }
            settings.widget_names.insert(id, name);
        })
    }

    pub fn remove_widget(&self, id: i32) -> Result<(), LauncherError> {
        self.edit_settings(|settings| {
            settings.widget_ids.retain(|&widget| widget != id);
            settings.widget_names.remove(&id);
        })
    }

    pub fn reload_weather(&self) -> Result<(), LauncherError> {
        let settings = self.settings()?;
        self.weather
            .lock()
            .unwrap_or_else(|error| error.into_inner())
            .set_config(settings.show_weather, settings.weather_location);
        Ok(())
    }

    pub fn weather_snapshot(&self) -> WeatherSnapshot {
        let mut weather = self
            .weather
            .lock()
            .unwrap_or_else(|error| error.into_inner());
        weather.tick();
        WeatherSnapshot {
            text: weather.display(),
            error: weather.error(),
        }
    }
}

impl DeviceInfoCore {
    fn settings(&self) -> Result<Settings, LauncherError> {
        Settings::load(&self.path).map_err(|_| LauncherError::SettingsUnreadable)
    }

    fn edit_settings(&self, edit: impl FnOnce(&mut Settings)) -> Result<(), LauncherError> {
        self.update_settings(|settings| {
            edit(settings);
            Ok(())
        })
    }

    fn update_settings(
        &self,
        edit: impl FnOnce(&mut Settings) -> Result<(), LauncherError>,
    ) -> Result<(), LauncherError> {
        let _guard = SETTINGS_EDITS
            .lock()
            .map_err(|_| LauncherError::SettingsUnwritable)?;
        let mut settings = self.settings()?;
        edit(&mut settings)?;
        settings
            .save(&self.path)
            .map_err(|_| LauncherError::SettingsUnwritable)
    }
}

#[derive(uniffi::Enum)]
pub enum ScreenTransition {
    Interactive,
    NonInteractive,
    Reset,
}

#[derive(uniffi::Record)]
pub struct ScreenTransitionEvent {
    pub transition: ScreenTransition,
    pub timestamp_millis: i64,
}

#[uniffi::export]
pub fn aggregate_screen_seconds(events: Vec<ScreenTransitionEvent>, from: i64, until: i64) -> i64 {
    let events: Vec<_> = events
        .into_iter()
        .map(|event| match event.transition {
            ScreenTransition::Interactive => ScreenEvent::On(event.timestamp_millis),
            ScreenTransition::NonInteractive => ScreenEvent::Off(event.timestamp_millis),
            ScreenTransition::Reset => ScreenEvent::Reset(event.timestamp_millis),
        })
        .collect();
    usage::screen_seconds(&events, from, until) as i64
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn device_edits_keep_legacy_preferences_and_restore_widget_ids() {
        let directory = tempfile::tempdir().unwrap();
        let path = directory.path().join("settings.json");
        std::fs::write(
            &path,
            br#"{"favorites":["example/Main"],"hidden_packages":["hidden"],"widget_ids":[42],"widget_names":{"42":"Calendar"}}"#,
        )
        .unwrap();
        let path_string = path.to_string_lossy().into_owned();
        let core = DeviceInfoCore::new(path_string.clone());
        assert_eq!(core.widgets().unwrap()[0].name, "Calendar");

        core.set_usage_period(true).unwrap();
        core.set_weather_location("34.7,137.7".into()).unwrap();
        core.register_widget(43, "Clock".into()).unwrap();
        core.remove_widget(42).unwrap();

        let restored = DeviceInfoCore::new(path_string);
        assert!(restored.preferences().unwrap().usage_last_24h);
        assert_eq!(
            restored.preferences().unwrap().weather_location,
            "34.7,137.7"
        );
        assert_eq!(restored.widgets().unwrap()[0].id, 43);
        assert!(matches!(
            restored.set_weather_location("91,137.7".into()),
            Err(LauncherError::InvalidWeatherLocation)
        ));

        let settings = Settings::load(&path).unwrap();
        assert_eq!(settings.favorites, ["example/Main"]);
        assert_eq!(settings.hidden_packages, ["hidden"]);
        assert_eq!(settings.widget_ids, [43]);
        assert!(!settings.widget_names.contains_key(&42));
    }

    #[test]
    fn home_edits_preserve_order_and_reject_growth_beyond_the_budget() {
        let directory = tempfile::tempdir().unwrap();
        let path = directory.path().join("settings.json");
        let core = DeviceInfoCore::new(path.to_string_lossy().into_owned());
        let installed = vec!["one/Main".into(), "two/Main".into(), "three/Main".into()];
        let change = |edit, height| core.edit_home(edit, height, installed.clone());

        for component in ["one/Main", "two/Main"] {
            change(
                HomeEdit::ToggleFavorite {
                    component: component.into(),
                },
                393.0,
            )
            .unwrap();
        }
        change(
            HomeEdit::MoveFavorite {
                component: "two/Main".into(),
                direction: -1,
            },
            393.0,
        )
        .unwrap();
        assert_eq!(
            core.home_preferences().unwrap().favorites,
            ["two/Main", "one/Main"]
        );
        assert!(matches!(
            change(
                HomeEdit::ToggleFavorite {
                    component: "three/Main".into()
                },
                393.0
            ),
            Err(LauncherError::HomeDoesNotFit)
        ));
        assert_eq!(
            core.home_preferences().unwrap().favorites,
            ["two/Main", "one/Main"]
        );
        change(HomeEdit::ShowMedia { enabled: false }, 393.0).unwrap();
        assert!(!core.home_preferences().unwrap().show_media);
    }

    #[test]
    fn foreign_screen_events_share_rust_interval_accounting() {
        let events = [
            (ScreenTransition::Interactive, 0),
            (ScreenTransition::NonInteractive, 12_000),
            (ScreenTransition::Interactive, 15_000),
        ]
        .into_iter()
        .map(|(transition, timestamp_millis)| ScreenTransitionEvent {
            transition,
            timestamp_millis,
        })
        .collect();
        assert_eq!(aggregate_screen_seconds(events, 10_000, 20_000), 7);
    }
}
