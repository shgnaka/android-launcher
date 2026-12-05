mod device_info;

use quiet_launcher::config::Settings;
use quiet_launcher::model::AppEntry;
use quiet_launcher::search::{AppSearch, ReadingSearch};
use std::collections::HashSet;
use std::fmt;
use std::path::Path;
use std::sync::Arc;

uniffi::setup_scaffolding!();

#[derive(uniffi::Record)]
pub struct LauncherApp {
    pub component: String,
    pub label: String,
}

#[derive(Debug, uniffi::Error)]
pub enum LauncherError {
    SettingsUnreadable,
    SettingsUnwritable,
    InvalidWeatherLocation,
    HomeDoesNotFit,
}

impl fmt::Display for LauncherError {
    fn fmt(&self, formatter: &mut fmt::Formatter<'_>) -> fmt::Result {
        formatter.write_str(match self {
            Self::SettingsUnreadable => "設定を読み込めません",
            Self::SettingsUnwritable => "設定を保存できません",
            Self::InvalidWeatherLocation => "緯度と経度を確認してください",
            Self::HomeDoesNotFit => "ホームに収まりません",
        })
    }
}

impl std::error::Error for LauncherError {}

#[derive(uniffi::Object)]
pub struct LauncherCore {
    apps: Vec<AppEntry>,
    search: ReadingSearch,
}

#[uniffi::export]
impl LauncherCore {
    #[uniffi::constructor]
    pub fn new(settings_path: String, apps: Vec<LauncherApp>) -> Result<Arc<Self>, LauncherError> {
        let settings = Settings::load(Path::new(&settings_path))
            .map_err(|_| LauncherError::SettingsUnreadable)?;
        Ok(Arc::new(Self::from_settings(settings, apps)))
    }

    pub fn search(&self, query: String) -> Vec<LauncherApp> {
        self.search
            .search(&query, &self.apps)
            .into_iter()
            .map(|app| LauncherApp {
                component: app.id.clone(),
                label: app.label.clone(),
            })
            .collect()
    }

    pub fn launch_target(&self, component: String) -> Option<String> {
        self.apps
            .iter()
            .find(|app| app.id == component)
            .map(|app| app.id.clone())
    }
}

impl LauncherCore {
    fn from_settings(settings: Settings, apps: Vec<LauncherApp>) -> Self {
        let mut seen = HashSet::new();
        let mut apps: Vec<_> = apps
            .into_iter()
            .filter(|app| !settings.is_hidden(&app.component) && seen.insert(app.component.clone()))
            .map(|app| AppEntry {
                id: app.component,
                label: app.label,
            })
            .collect();
        apps.sort_by_cached_key(|app| (app.label.to_lowercase(), app.id.clone()));
        Self {
            apps,
            search: ReadingSearch::with_readings(settings.search_readings),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn rejects_an_unreadable_settings_file() {
        let path = Path::new(env!("CARGO_MANIFEST_DIR")).join("Cargo.toml");
        assert!(matches!(
            LauncherCore::new(path.to_string_lossy().into_owned(), Vec::new()),
            Err(LauncherError::SettingsUnreadable)
        ));
    }

    #[test]
    fn search_and_launch_respect_saved_readings_and_hidden_packages() {
        let settings = Settings {
            hidden_packages: vec!["hidden".into()],
            search_readings: [("visible/First".into(), "みどり".into())].into(),
            ..Settings::default()
        };
        let apps = ["visible/First", "visible/Second", "hidden/First"].map(|id| LauncherApp {
            component: id.into(),
            label: "LINE".into(),
        });
        let core = LauncherCore::from_settings(settings, apps.into());
        let components = |query: &str| {
            core.search(query.into())
                .into_iter()
                .map(|app| app.component)
                .collect::<Vec<_>>()
        };

        assert_eq!(components("らいん"), ["visible/First", "visible/Second"]);
        assert_eq!(components("midori"), ["visible/First"]);
        assert!(components("らい").is_empty());
        assert_eq!(
            core.launch_target("visible/Second".into()).as_deref(),
            Some("visible/Second")
        );
        assert_eq!(core.launch_target("hidden/First".into()), None);
    }
}
