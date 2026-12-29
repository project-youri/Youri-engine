# WE Manager → Kotlin porting inventory

Verdicts are automatic (file name, type and imports), to be confirmed when each file is read.

| File | Lines | Desktop API calls | Verdict |
|---|---|---|---|
| App.tsx | 69 | 1 | Rewrite UI as XML + View code |
| components/common/Advanced.tsx | 20 | 0 | Rewrite UI as XML + View code |
| components/common/BackgroundOptimizeNotice.tsx | 68 | 0 | Rewrite UI as XML + View code |
| components/common/CompatBadge.tsx | 39 | 0 | Rewrite UI as XML + View code |
| components/common/ContextMenu.tsx | 187 | 0 | Rewrite UI as XML + View code |
| components/common/CopyField.tsx | 37 | 0 | Rewrite UI as XML + View code |
| components/common/CutRangesEditor.tsx | 136 | 0 | Rewrite UI as XML + View code |
| components/common/CutRangesParts.tsx | 134 | 0 | Rewrite UI as XML + View code |
| components/common/DetailSidebar.tsx | 337 | 5 | Rewrite UI as XML + View code |
| components/common/FilterPanel.tsx | 194 | 0 | Rewrite UI as XML + View code |
| components/common/FontNotice.tsx | 46 | 1 | Rewrite UI as XML + View code |
| components/common/FormFields.tsx | 66 | 0 | Rewrite UI as XML + View code |
| components/common/GridCard.tsx | 231 | 0 | Rewrite UI as XML + View code |
| components/common/GridControls.tsx | 193 | 0 | Rewrite UI as XML + View code |
| components/common/HotkeyDialog.tsx | 19 | 0 | Drop / rethink (desktop, Linux or Steam only) |
| components/common/HotkeyEditor.tsx | 180 | 4 | Drop / rethink (desktop, Linux or Steam only) |
| components/common/InlineNameInput.tsx | 27 | 0 | Rewrite UI as XML + View code |
| components/common/OptimizeOptionsForm.tsx | 61 | 0 | Rewrite UI as XML + View code |
| components/common/OptimizeRows.tsx | 146 | 0 | Rewrite UI as XML + View code |
| components/common/OptimizeVideoModal.tsx | 78 | 1 | Rewrite UI as XML + View code |
| components/common/OptimizeVideoParts.tsx | 157 | 0 | Rewrite UI as XML + View code |
| components/common/PickerParts.tsx | 116 | 0 | Rewrite UI as XML + View code |
| components/common/PlayScreenPrompt.tsx | 64 | 0 | Drop / rethink (desktop, Linux or Steam only) |
| components/common/PlaybackHotkeys.tsx | 9 | 1 | Drop / rethink (desktop, Linux or Steam only) |
| components/common/PreviewImage.tsx | 215 | 0 | Rewrite UI as XML + View code |
| components/common/PreviewSizeToggle.tsx | 41 | 0 | Rewrite UI as XML + View code |
| components/common/PromptDialog.tsx | 81 | 0 | Rewrite UI as XML + View code |
| components/common/QuickOptimizeNotice.tsx | 75 | 1 | Rewrite UI as XML + View code |
| components/common/RangeInput.tsx | 58 | 0 | Rewrite UI as XML + View code |
| components/common/Reorderable.tsx | 145 | 0 | Rewrite UI as XML + View code |
| components/common/ResizableWidth.tsx | 65 | 0 | Rewrite UI as XML + View code |
| components/common/ScreenSelect.tsx | 31 | 0 | Drop / rethink (desktop, Linux or Steam only) |
| components/common/ShortcutRow.tsx | 220 | 2 | Rewrite UI as XML + View code |
| components/common/SpanScreensPrompt.tsx | 67 | 0 | Drop / rethink (desktop, Linux or Steam only) |
| components/common/Toast.tsx | 59 | 0 | Rewrite UI as XML + View code |
| components/common/Toggle.tsx | 35 | 0 | Rewrite UI as XML + View code |
| components/common/ToggleRow.tsx | 25 | 0 | Rewrite UI as XML + View code |
| components/common/WallpaperContextMenu.tsx | 70 | 0 | Rewrite UI as XML + View code |
| components/common/WallpaperContextMenuParts.tsx | 240 | 4 | Rewrite UI as XML + View code |
| components/common/inputClass.ts | 2 | 0 | Port logic to Kotlin |
| components/common/sidebar/ActionsSection.tsx | 159 | 1 | Rewrite UI as XML + View code |
| components/common/sidebar/AlignmentSection.tsx | 93 | 0 | Rewrite UI as XML + View code |
| components/common/sidebar/AudioReactivitySection.tsx | 97 | 1 | Rewrite UI as XML + View code |
| components/common/sidebar/BasicsRows.tsx | 220 | 0 | Rewrite UI as XML + View code |
| components/common/sidebar/BasicsSection.tsx | 82 | 0 | Rewrite UI as XML + View code |
| components/common/sidebar/CommitRange.tsx | 29 | 0 | Rewrite UI as XML + View code |
| components/common/sidebar/CompatSection.tsx | 118 | 0 | Rewrite UI as XML + View code |
| components/common/sidebar/CustomArgsSection.tsx | 56 | 0 | Rewrite UI as XML + View code |
| components/common/sidebar/EffectsSection.tsx | 98 | 1 | Rewrite UI as XML + View code |
| components/common/sidebar/EngineFlagsSection.tsx | 169 | 0 | Rewrite UI as XML + View code |
| components/common/sidebar/ImageAdjustmentsSection.tsx | 145 | 0 | Rewrite UI as XML + View code |
| components/common/sidebar/LayersSection.tsx | 149 | 0 | Rewrite UI as XML + View code |
| components/common/sidebar/PositionSection.tsx | 65 | 0 | Rewrite UI as XML + View code |
| components/common/sidebar/PropertiesSection.tsx | 144 | 1 | Rewrite UI as XML + View code |
| components/common/sidebar/SceneToggles.tsx | 106 | 0 | Rewrite UI as XML + View code |
| components/common/sidebar/SidebarSection.tsx | 40 | 0 | Rewrite UI as XML + View code |
| components/common/sidebar/SoundTracksSection.tsx | 78 | 0 | Rewrite UI as XML + View code |
| components/common/sidebar/SpanSection.tsx | 56 | 0 | Drop / rethink (desktop, Linux or Steam only) |
| components/common/sidebar/ThumbnailSection.tsx | 99 | 4 | Rewrite UI as XML + View code |
| components/common/sidebar/VideoTrimParts.tsx | 66 | 0 | Rewrite UI as XML + View code |
| components/common/sidebar/VideoTrimSection.tsx | 140 | 0 | Rewrite UI as XML + View code |
| components/common/sidebar/VisibilityRow.tsx | 52 | 0 | Rewrite UI as XML + View code |
| components/common/sidebar/VoteButtons.tsx | 148 | 1 | Rewrite UI as XML + View code |
| components/common/sidebar/sidebarPatch.ts | 40 | 0 | Port logic to Kotlin |
| components/common/sidebar/sidebarPersist.ts | 87 | 6 | Replace with ViewModel / StateFlow |
| components/common/sidebar/useDraftCommit.ts | 22 | 0 | Replace with ViewModel / StateFlow |
| components/common/sidebar/useSceneObjects.ts | 11 | 1 | Replace with ViewModel / StateFlow |
| components/common/sidebar/useTrimEdit.ts | 82 | 0 | Replace with ViewModel / StateFlow |
| components/common/useCutPreview.ts | 37 | 0 | Replace with ViewModel / StateFlow |
| components/common/useOptimizeForm.ts | 100 | 0 | Replace with ViewModel / StateFlow |
| components/common/useOptimizeSession.ts | 196 | 8 | Replace with ViewModel / StateFlow |
| components/common/wallpaperMenuActions.ts | 78 | 4 | Replace with ViewModel / StateFlow |
| components/common/wallpaperMenuTargets.ts | 27 | 0 | Port logic to Kotlin |
| components/create/NewWallpaperHost.tsx | 41 | 1 | Rewrite UI as XML + View code |
| components/create/NewWallpaperModal.tsx | 64 | 0 | Rewrite UI as XML + View code |
| components/create/NewWallpaperParts.tsx | 155 | 1 | Rewrite UI as XML + View code |
| components/create/newWallpaperQueue.ts | 31 | 1 | Replace with ViewModel / StateFlow |
| components/create/useFileDrop.ts | 60 | 0 | Replace with ViewModel / StateFlow |
| components/create/useNewWallpaper.ts | 118 | 6 | Replace with ViewModel / StateFlow |
| components/layout/AppParts.tsx | 128 | 0 | Rewrite UI as XML + View code |
| components/layout/BackupNotice.tsx | 22 | 0 | Rewrite UI as XML + View code |
| components/layout/FolderPlaylistsNotice.tsx | 39 | 0 | Rewrite UI as XML + View code |
| components/layout/GnomeExtensionNotice.tsx | 84 | 2 | Drop / rethink (desktop, Linux or Steam only) |
| components/layout/GraphicsNotice.tsx | 83 | 2 | Rewrite UI as XML + View code |
| components/layout/NoticeBar.tsx | 26 | 0 | Rewrite UI as XML + View code |
| components/layout/Sidebar.tsx | 56 | 0 | Rewrite UI as XML + View code |
| components/layout/StatusBar.tsx | 76 | 5 | Rewrite UI as XML + View code |
| components/layout/SteamCheckNotice.tsx | 19 | 0 | Drop / rethink (desktop, Linux or Steam only) |
| components/layout/WorkshopLockNotice.tsx | 64 | 2 | Drop / rethink (desktop, Linux or Steam only) |
| components/library/CardActionButtons.tsx | 95 | 0 | Rewrite UI as XML + View code |
| components/library/CardFeatureBadges.tsx | 35 | 0 | Rewrite UI as XML + View code |
| components/library/FolderPanel.tsx | 177 | 0 | Rewrite UI as XML + View code |
| components/library/LibraryFilterPanel.tsx | 182 | 0 | Rewrite UI as XML + View code |
| components/library/LibraryGrid.tsx | 169 | 0 | Rewrite UI as XML + View code |
| components/library/LibraryMenus.tsx | 99 | 0 | Rewrite UI as XML + View code |
| components/library/LibrarySelectionBar.tsx | 109 | 0 | Rewrite UI as XML + View code |
| components/library/LibraryToolbar.tsx | 131 | 0 | Rewrite UI as XML + View code |
| components/library/LibraryView.tsx | 180 | 0 | Rewrite UI as XML + View code |
| components/library/WallpaperCard.tsx | 127 | 0 | Rewrite UI as XML + View code |
| components/library/WallpaperListRow.tsx | 98 | 0 | Rewrite UI as XML + View code |
| components/library/WallpaperTile.tsx | 163 | 0 | Rewrite UI as XML + View code |
| components/library/cardViewProps.ts | 22 | 0 | Replace with ViewModel / StateFlow |
| components/library/libraryFilters.ts | 159 | 0 | Partly ported: library/LibraryFilter.kt |
| components/library/libraryMatch.ts | 102 | 0 | Partly ported: library/LibraryFilter.kt |
| components/library/useBackupProgress.ts | 50 | 1 | Replace with ViewModel / StateFlow |
| components/library/useCurrentPlaylist.ts | 39 | 1 | Replace with ViewModel / StateFlow |
| components/library/useFolderTree.ts | 174 | 4 | Replace with ViewModel / StateFlow |
| components/library/useLibraryItems.ts | 105 | 4 | Replace with ViewModel / StateFlow |
| components/library/useLibraryJobs.ts | 110 | 4 | Replace with ViewModel / StateFlow |
| components/library/useLibraryPaging.ts | 21 | 0 | Replace with ViewModel / StateFlow |
| components/library/useWallpaperCard.ts | 147 | 6 | Replace with ViewModel / StateFlow |
| components/playlist/ConfigImportReport.tsx | 7 | 0 | Rewrite UI as XML + View code |
| components/playlist/FolderPlaylistsDialog.tsx | 74 | 1 | Rewrite UI as XML + View code |
| components/playlist/PlaylistImportReport.tsx | 62 | 0 | Rewrite UI as XML + View code |
| components/playlist/PlaylistItemRow.tsx | 217 | 0 | Rewrite UI as XML + View code |
| components/playlist/PlaylistItemsList.tsx | 108 | 0 | Rewrite UI as XML + View code |
| components/playlist/PlaylistListPanel.tsx | 239 | 3 | Rewrite UI as XML + View code |
| components/playlist/PlaylistSettingsBar.tsx | 178 | 0 | Rewrite UI as XML + View code |
| components/playlist/PlaylistTransport.tsx | 100 | 0 | Rewrite UI as XML + View code |
| components/playlist/PlaylistsView.tsx | 173 | 0 | Rewrite UI as XML + View code |
| components/playlist/WallpaperPickerModal.tsx | 65 | 0 | Rewrite UI as XML + View code |
| components/playlist/usePlaylistEdits.ts | 58 | 5 | Replace with ViewModel / StateFlow |
| components/playlist/usePlaylistPlayback.ts | 66 | 7 | Replace with ViewModel / StateFlow |
| components/playlist/usePlaylistTransfer.ts | 45 | 2 | Replace with ViewModel / StateFlow |
| components/settings/ActionPicker.tsx | 145 | 0 | Rewrite UI as XML + View code |
| components/settings/AppRuleSettings.tsx | 163 | 4 | Drop / rethink (desktop, Linux or Steam only) |
| components/settings/AppearanceSettings.tsx | 195 | 1 | Rewrite UI as XML + View code |
| components/settings/AudioInputSettings.tsx | 106 | 2 | Rewrite UI as XML + View code |
| components/settings/AutomuteIgnoreSettings.tsx | 49 | 1 | Drop / rethink (desktop, Linux or Steam only) |
| components/settings/CardBadgeSettings.tsx | 45 | 1 | Rewrite UI as XML + View code |
| components/settings/CardBorderSettings.tsx | 95 | 1 | Rewrite UI as XML + View code |
| components/settings/ConfigImportSection.tsx | 50 | 0 | Rewrite UI as XML + View code |
| components/settings/DefaultVolumeSetting.tsx | 36 | 1 | Rewrite UI as XML + View code |
| components/settings/DesktopIconsSection.tsx | 65 | 0 | Drop / rethink (desktop, Linux or Steam only) |
| components/settings/DiagnosticsSettings.tsx | 60 | 2 | Rewrite UI as XML + View code |
| components/settings/DiagnosticsTargetModal.tsx | 89 | 0 | Rewrite UI as XML + View code |
| components/settings/DisplayPanel.tsx | 134 | 0 | Rewrite UI as XML + View code |
| components/settings/DisplaySettings.tsx | 127 | 5 | Rewrite UI as XML + View code |
| components/settings/EnginePanel.tsx | 29 | 0 | Rewrite UI as XML + View code |
| components/settings/FontSettings.tsx | 70 | 2 | Rewrite UI as XML + View code |
| components/settings/FpsOptionsSection.tsx | 123 | 0 | Rewrite UI as XML + View code |
| components/settings/FullscreenPauseIgnoreSettings.tsx | 36 | 1 | Drop / rethink (desktop, Linux or Steam only) |
| components/settings/HotkeySettings.tsx | 11 | 0 | Drop / rethink (desktop, Linux or Steam only) |
| components/settings/LanSyncSettings.tsx | 231 | 3 | Drop / rethink (desktop, Linux or Steam only) |
| components/settings/LanguageSelect.tsx | 37 | 1 | Rewrite UI as XML + View code |
| components/settings/LedSettings.tsx | 73 | 1 | Drop / rethink (desktop, Linux or Steam only) |
| components/settings/LibraryFoldersSettings.tsx | 106 | 3 | Rewrite UI as XML + View code |
| components/settings/LibraryPanel.tsx | 203 | 0 | Rewrite UI as XML + View code |
| components/settings/LoaderSettings.tsx | 63 | 1 | Rewrite UI as XML + View code |
| components/settings/LweInstallParts.tsx | 84 | 0 | Drop / rethink (desktop, Linux or Steam only) |
| components/settings/LweInstallSection.tsx | 122 | 0 | Drop / rethink (desktop, Linux or Steam only) |
| components/settings/LweKillSection.tsx | 62 | 0 | Drop / rethink (desktop, Linux or Steam only) |
| components/settings/LweSourceBuild.tsx | 115 | 0 | Drop / rethink (desktop, Linux or Steam only) |
| components/settings/PerformancePanel.tsx | 51 | 0 | Rewrite UI as XML + View code |
| components/settings/PerformanceParts.tsx | 169 | 2 | Rewrite UI as XML + View code |
| components/settings/PerformanceSettings.tsx | 134 | 3 | Rewrite UI as XML + View code |
| components/settings/ProfileSettings.tsx | 86 | 3 | Rewrite UI as XML + View code |
| components/settings/RuleParts.tsx | 160 | 0 | Rewrite UI as XML + View code |
| components/settings/ScheduleSettings.tsx | 133 | 4 | Rewrite UI as XML + View code |
| components/settings/ScheduleTriggerEditor.tsx | 72 | 0 | Rewrite UI as XML + View code |
| components/settings/SettingsCard.tsx | 11 | 0 | Rewrite UI as XML + View code |
| components/settings/SettingsTabs.tsx | 98 | 0 | Rewrite UI as XML + View code |
| components/settings/SettingsView.tsx | 109 | 1 | Rewrite UI as XML + View code |
| components/settings/SplitScreenSettings.tsx | 248 | 2 | Drop / rethink (desktop, Linux or Steam only) |
| components/settings/SubscribeFromListSettings.tsx | 73 | 0 | Rewrite UI as XML + View code |
| components/settings/SystemPanel.tsx | 102 | 0 | Rewrite UI as XML + View code |
| components/settings/TroubleshootingPanel.tsx | 55 | 0 | Rewrite UI as XML + View code |
| components/settings/UpdateSettings.tsx | 92 | 2 | Rewrite UI as XML + View code |
| components/settings/VideoDefaultsSettings.tsx | 188 | 0 | Rewrite UI as XML + View code |
| components/settings/VideoToolsSettings.tsx | 78 | 4 | Rewrite UI as XML + View code |
| components/settings/WorkshopAcfSettings.tsx | 90 | 0 | Drop / rethink (desktop, Linux or Steam only) |
| components/settings/WorkshopLockSettings.tsx | 59 | 0 | Drop / rethink (desktop, Linux or Steam only) |
| components/settings/useConfigImport.ts | 29 | 0 | Replace with ViewModel / StateFlow |
| components/settings/useDesktopIconsSettings.ts | 44 | 6 | Drop / rethink (desktop, Linux or Steam only) |
| components/settings/useDisplaySettings.ts | 78 | 5 | Replace with ViewModel / StateFlow |
| components/settings/useFpsSettings.ts | 53 | 4 | Replace with ViewModel / StateFlow |
| components/settings/useLibrarySettings.ts | 76 | 5 | Replace with ViewModel / StateFlow |
| components/settings/useLweSettings.ts | 191 | 20 | Drop / rethink (desktop, Linux or Steam only) |
| components/settings/useSystemSettings.ts | 55 | 3 | Replace with ViewModel / StateFlow |
| components/settings/useTroubleshootingSettings.ts | 38 | 3 | Port logic to Kotlin |
| components/setup/SetupScreen.tsx | 211 | 4 | Rewrite UI as XML + View code |
| components/updates/UpdateCheckChoices.tsx | 36 | 0 | Rewrite UI as XML + View code |
| components/updates/UpdateNotice.tsx | 189 | 5 | Rewrite UI as XML + View code |
| components/updates/UpdatePrompt.tsx | 48 | 1 | Rewrite UI as XML + View code |
| components/updates/VersionPicker.tsx | 168 | 4 | Rewrite UI as XML + View code |
| components/workshop/ChooseUploadModal.tsx | 70 | 1 | Drop / rethink (desktop, Linux or Steam only) |
| components/workshop/ChooseUploadParts.tsx | 75 | 1 | Drop / rethink (desktop, Linux or Steam only) |
| components/workshop/DeleteUploadsModal.tsx | 141 | 2 | Drop / rethink (desktop, Linux or Steam only) |
| components/workshop/PublishModal.tsx | 164 | 4 | Drop / rethink (desktop, Linux or Steam only) |
| components/workshop/PublishParts.tsx | 172 | 1 | Drop / rethink (desktop, Linux or Steam only) |
| components/workshop/PublishedRangePicker.tsx | 106 | 0 | Drop / rethink (desktop, Linux or Steam only) |
| components/workshop/TrendWindowPicker.tsx | 67 | 0 | Rewrite UI as XML + View code |
| components/workshop/WorkshopBrowser.tsx | 235 | 0 | Rewrite UI as XML + View code |
| components/workshop/WorkshopBrowserParts.tsx | 99 | 0 | Rewrite UI as XML + View code |
| components/workshop/WorkshopCard.tsx | 231 | 0 | Rewrite UI as XML + View code |
| components/workshop/WorkshopContextMenu.tsx | 135 | 0 | Rewrite UI as XML + View code |
| components/workshop/WorkshopFilterPanel.tsx | 208 | 0 | Rewrite UI as XML + View code |
| components/workshop/WorkshopResultsFooter.tsx | 67 | 0 | Rewrite UI as XML + View code |
| components/workshop/WorkshopToolbar.tsx | 214 | 0 | Rewrite UI as XML + View code |
| components/workshop/chooseUploadOutcome.ts | 16 | 0 | Drop / rethink (desktop, Linux or Steam only) |
| components/workshop/dayPickerParts.tsx | 16 | 0 | Rewrite UI as XML + View code |
| components/workshop/useIgnoredCreators.ts | 22 | 3 | Replace with ViewModel / StateFlow |
| components/workshop/useWorkshopFilters.ts | 122 | 0 | Replace with ViewModel / StateFlow |
| components/workshop/useWorkshopResults.ts | 124 | 2 | Replace with ViewModel / StateFlow |
| components/workshop/workshopDownloadSize.ts | 30 | 0 | Port logic to Kotlin |
| components/workshop/workshopFilters.ts | 163 | 0 | Port logic to Kotlin |
| components/workshop/workshopMatch.ts | 57 | 0 | Port logic to Kotlin |
| constants/engineFlags.ts | 301 | 0 | Port logic to Kotlin |
| constants/weFilters.ts | 127 | 0 | Port logic to Kotlin |
| hooks/createOpenable.ts | 20 | 0 | Replace with ViewModel / StateFlow |
| hooks/externalStore.ts | 19 | 0 | Replace with ViewModel / StateFlow |
| hooks/queries.ts | 222 | 13 | Replace with ViewModel / StateFlow |
| hooks/useAdvancedSettings.ts | 17 | 0 | Port logic to Kotlin |
| hooks/useAppEvents.ts | 108 | 5 | Replace with ViewModel / StateFlow |
| hooks/useBackgroundOptimize.ts | 52 | 3 | Port logic to Kotlin |
| hooks/useBackupNotice.ts | 31 | 0 | Port logic to Kotlin |
| hooks/useBoolSetting.ts | 14 | 0 | Replace with ViewModel / StateFlow |
| hooks/useBusy.ts | 16 | 0 | Replace with ViewModel / StateFlow |
| hooks/useCardBorders.ts | 77 | 1 | Replace with ViewModel / StateFlow |
| hooks/useClickOutside.ts | 16 | 0 | Replace with ViewModel / StateFlow |
| hooks/useContextMenuPosition.ts | 70 | 0 | Replace with ViewModel / StateFlow |
| hooks/useDisplayTargets.ts | 37 | 3 | Replace with ViewModel / StateFlow |
| hooks/useFavorites.ts | 95 | 3 | Replace with ViewModel / StateFlow |
| hooks/useFontAdd.ts | 27 | 1 | Replace with ViewModel / StateFlow |
| hooks/useHotkeys.ts | 29 | 1 | Drop / rethink (desktop, Linux or Steam only) |
| hooks/useKeyedCommits.ts | 60 | 0 | Replace with ViewModel / StateFlow |
| hooks/useLibraryTasks.ts | 32 | 0 | Port logic to Kotlin |
| hooks/useMarquee.ts | 87 | 0 | Replace with ViewModel / StateFlow |
| hooks/useOrderedPlaylists.ts | 16 | 0 | Replace with ViewModel / StateFlow |
| hooks/usePersistentState.ts | 42 | 0 | Replace with ViewModel / StateFlow |
| hooks/usePreviewSize.ts | 38 | 0 | Replace with ViewModel / StateFlow |
| hooks/usePromptHost.ts | 34 | 0 | Replace with ViewModel / StateFlow |
| hooks/useQuickOptimize.ts | 86 | 5 | Port logic to Kotlin |
| hooks/useResetPageOnChange.ts | 12 | 0 | Replace with ViewModel / StateFlow |
| hooks/useScrollTopOnChange.ts | 11 | 0 | Replace with ViewModel / StateFlow |
| hooks/useSelectableGrid.ts | 86 | 0 | Replace with ViewModel / StateFlow |
| hooks/useStableCallback.ts | 9 | 0 | Replace with ViewModel / StateFlow |
| hooks/useSteamCheckNotice.ts | 14 | 0 | Drop / rethink (desktop, Linux or Steam only) |
| hooks/useSubscriptionQueue.ts | 189 | 2 | Replace with ViewModel / StateFlow |
| hooks/useTransientFlag.ts | 27 | 0 | Replace with ViewModel / StateFlow |
| hooks/useVotes.ts | 92 | 3 | Replace with ViewModel / StateFlow |
| hooks/useWallpaperActions.ts | 174 | 11 | Replace with ViewModel / StateFlow |
| hooks/useWeConfigImport.ts | 30 | 2 | Port logic to Kotlin |
| hooks/useWorkshopLock.ts | 21 | 2 | Drop / rethink (desktop, Linux or Steam only) |
| i18n.tsx | 81 | 0 | Rewrite UI as XML + View code |
| main.tsx | 28 | 0 | Rewrite UI as XML + View code |
| utils/appearance.ts | 40 | 0 | Port logic to Kotlin |
| utils/array.ts | 3 | 0 | Port logic to Kotlin |
| utils/async.ts | 8 | 0 | Port logic to Kotlin |
| utils/clipboard.ts | 10 | 0 | Port logic to Kotlin |
| utils/dom.ts | 21 | 0 | Replace with ViewModel / StateFlow |
| utils/format.ts | 6 | 0 | Port logic to Kotlin |
| utils/gridSelection.ts | 67 | 0 | Port logic to Kotlin |
| utils/keyedCommitter.ts | 38 | 0 | Port logic to Kotlin |
| utils/math.ts | 1 | 0 | Port logic to Kotlin |
| utils/optimizeOptions.ts | 38 | 0 | Port logic to Kotlin |
| utils/optimizePlan.ts | 116 | 0 | Port logic to Kotlin |
| utils/preview.ts | 12 | 0 | Port logic to Kotlin |
| utils/rangeCommit.ts | 29 | 0 | Port logic to Kotlin |
| utils/screens.ts | 6 | 0 | Port logic to Kotlin |
| utils/searchQuery.ts | 37 | 0 | Port logic to Kotlin |
| utils/steam.ts | 26 | 1 | Port logic to Kotlin |
| utils/storage.ts | 16 | 0 | Port logic to Kotlin |
| utils/wallpaper.ts | 110 | 1 | Port logic to Kotlin |
