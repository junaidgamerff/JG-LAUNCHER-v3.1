package net.kdt.pojavlaunch.fragments;

import static net.kdt.pojavlaunch.Tools.dialogOnUiThread;
import static net.kdt.pojavlaunch.Tools.hasMods;
import static net.kdt.pojavlaunch.Tools.hasNoOnlineProfileDialog;
import static net.kdt.pojavlaunch.Tools.hasOnlineProfile;
import static net.kdt.pojavlaunch.Tools.openPath;
import static net.kdt.pojavlaunch.Tools.runOnUiThread;
import static net.kdt.pojavlaunch.Tools.shareLog;

import android.app.Dialog;
import android.content.Intent;
import android.os.Bundle;
import android.text.method.LinkMovementMethod;
import android.util.Log;
import android.view.View;
import android.widget.Button;
import android.widget.ImageButton;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.core.text.HtmlCompat;
import androidx.appcompat.app.AlertDialog;
import androidx.fragment.app.Fragment;

import com.kdt.mcgui.mcVersionSpinner;

import net.kdt.pojavlaunch.CustomControlsActivity;
import net.kdt.pojavlaunch.PojavProfile;
import net.kdt.pojavlaunch.R;
import net.kdt.pojavlaunch.Tools;
import net.kdt.pojavlaunch.extra.ExtraConstants;
import net.kdt.pojavlaunch.extra.ExtraCore;
import net.kdt.pojavlaunch.modloaders.LWJGL3ifyUtils;
import net.kdt.pojavlaunch.prefs.LauncherPreferences;
import net.kdt.pojavlaunch.progresskeeper.ProgressKeeper;
import net.kdt.pojavlaunch.skin.OfflineSkinStore;
import net.kdt.pojavlaunch.value.MinecraftAccount;
import net.kdt.pojavlaunch.value.launcherprofiles.LauncherProfiles;
import net.kdt.pojavlaunch.value.launcherprofiles.MinecraftProfile;

import java.io.File;
import java.io.IOException;
import java.util.List;

public class MainMenuFragment extends Fragment {
    public static final String TAG = "MainMenuFragment";

    private mcVersionSpinner mVersionSpinner;
    private Button mOfflineSkinButton;
    private String mSkinTargetUsername;
    private final ActivityResultLauncher<String[]> skinPicker =
            registerForActivityResult(new ActivityResultContracts.OpenDocument(), uri -> {
                if (uri == null) return;
                if (getContext() == null || mSkinTargetUsername == null) return;
                MinecraftAccount account = MinecraftAccount.load(mSkinTargetUsername);
                try {
                    OfflineSkinStore.importSkin(requireContext(), account, uri);
                    Toast.makeText(requireContext(), R.string.offline_skin_applied, Toast.LENGTH_LONG).show();
                } catch (IOException e) {
                    Log.e(TAG, "Could not apply the Offline skin.", e);
                    Toast.makeText(requireContext(), e.getMessage(), Toast.LENGTH_LONG).show();
                }
            });

    public MainMenuFragment(){
        super(R.layout.fragment_launcher);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        Button mNewsButton = view.findViewById(R.id.news_button);
        Button mDiscordButton = view.findViewById(R.id.discord_button);
        Button mCustomControlButton = view.findViewById(R.id.custom_control_button);
        Button mInstallJarButton = view.findViewById(R.id.install_jar_button);
        Button mShareLogsButton = view.findViewById(R.id.share_logs_button);
        Button mOpenDirectoryButton = view.findViewById(R.id.open_files_button);
        Button mAboutButton = view.findViewById(R.id.about_button);
        mOfflineSkinButton = view.findViewById(R.id.offline_skin_button);

        ImageButton mEditProfileButton = view.findViewById(R.id.edit_profile_button);
        Button mPlayButton = view.findViewById(R.id.play_button);
        mVersionSpinner = view.findViewById(R.id.mc_version_spinner);

        mNewsButton.setOnClickListener(v -> Tools.openURL(requireActivity(), Tools.URL_HOME));
        mDiscordButton.setOnClickListener(v -> Tools.openURL(requireActivity(), getString(R.string.discord_invite)));
        mCustomControlButton.setOnClickListener(v -> startActivity(new Intent(requireContext(), CustomControlsActivity.class)));
        if (hasOnlineProfile()) {
            mInstallJarButton.setOnClickListener(v -> runInstallerWithConfirmation(false));
            mInstallJarButton.setOnLongClickListener(v -> {
                runInstallerWithConfirmation(true);
                return true;
            });
        } else mInstallJarButton.setOnClickListener(v -> hasNoOnlineProfileDialog(requireActivity()));
        mEditProfileButton.setOnClickListener(v -> mVersionSpinner.openProfileEditor(requireActivity()));

        mPlayButton.setOnClickListener(v -> {
            if (Tools.hasMods("sodium") && !(LauncherPreferences.DEFAULT_PREF.getBoolean("sodium_override", false))) {
                AlertDialog sodiumWarningDialog = new AlertDialog.Builder(requireContext())
                        .setTitle(R.string.sodium_warning_title)
                        .setMessage(R.string.sodium_warning_message)
                        .setNeutralButton(R.string.delete_sodium, (d,w)-> {
                            Tools.deleteSodiumMods();
                            ExtraCore.setValue(ExtraConstants.LAUNCH_GAME, true);
                        })
                        .create();
                sodiumWarningDialog.show();
            } else ExtraCore.setValue(ExtraConstants.LAUNCH_GAME, true);
        });

        mShareLogsButton.setOnClickListener((v) -> shareLog(requireContext()));

        mOpenDirectoryButton.setOnClickListener((v)-> {
            if (Tools.isDemoProfile(v.getContext())){ // Say a different message when on demo profile since they might see the hidden demo folder
                hasNoOnlineProfileDialog(getActivity(), getString(R.string.demo_unsupported), getString(R.string.change_account));
            } else if (!hasOnlineProfile()) { // Otherwise display the generic pop-up to log in
                hasNoOnlineProfileDialog(requireActivity());
            } else openPath(v.getContext(), getCurrentProfileDirectory(), false);

        });

        mAboutButton.setOnClickListener(v -> {
            final String aboutHtml;
            try {
                aboutHtml = Tools.read(requireContext().getAssets().open("about_en.txt"));
            } catch (IOException e) {
                Log.e(TAG, "Failed to load About information", e);
                Toast.makeText(requireContext(), R.string.about_load_error, Toast.LENGTH_LONG).show();
                return;
            }

            TextView aboutText = new TextView(requireContext());
            aboutText.setText(HtmlCompat.fromHtml(aboutHtml, HtmlCompat.FROM_HTML_MODE_LEGACY));
            aboutText.setMovementMethod(LinkMovementMethod.getInstance());
            aboutText.setLinkTextColor(getResources().getColor(R.color.minebutton_color));
            int padding = (int) (24 * getResources().getDisplayMetrics().density);
            aboutText.setPadding(padding, padding, padding, padding);
            new AlertDialog.Builder(requireContext())
                    .setTitle(R.string.about_title)
                    .setView(aboutText)
                    .setPositiveButton(android.R.string.ok, null)
                    .show();
        });
        mOfflineSkinButton.setOnClickListener(v -> showOfflineSkinOptions());

        mNewsButton.setOnLongClickListener((v)->{
            Tools.swapFragment(requireActivity(), GamepadMapperFragment.class, GamepadMapperFragment.TAG, null);
            return true;
        });
    }

    private File getCurrentProfileDirectory() {
        String currentProfile = LauncherPreferences.DEFAULT_PREF.getString(LauncherPreferences.PREF_KEY_CURRENT_PROFILE, null);
        if(!Tools.isValidString(currentProfile)) return new File(Tools.DIR_GAME_NEW);
        LauncherProfiles.load();
        MinecraftProfile profileObject = LauncherProfiles.mainProfileJson.profiles.get(currentProfile);
        if(profileObject == null) return new File(Tools.DIR_GAME_NEW);
        return Tools.getGameDirPath(profileObject);
    }

    @Override
    public void onResume() {
        super.onResume();
        mVersionSpinner.reloadProfiles();
        MinecraftAccount account = PojavProfile.getCurrentProfileContent(requireContext(), null);
        mOfflineSkinButton.setVisibility(account != null && account.isLocal() ? View.VISIBLE : View.GONE);
    }

    private void showOfflineSkinOptions() {
        MinecraftAccount account = PojavProfile.getCurrentProfileContent(requireContext(), null);
        if (account == null || !account.isLocal()) {
            Toast.makeText(requireContext(), R.string.offline_skin_requires_offline_account, Toast.LENGTH_LONG).show();
            return;
        }
        mSkinTargetUsername = account.username;
        List<String> options = new java.util.ArrayList<>();
        options.add(getString(R.string.offline_skin_choose_png));
        options.add(getString(R.string.offline_skin_toggle_model));
        if (OfflineSkinStore.hasSkin(requireContext(), account)) {
            options.add(getString(R.string.offline_skin_remove));
        }
        new AlertDialog.Builder(requireContext())
                .setTitle(R.string.offline_skin_title)
                .setItems(options.toArray(new String[0]), (dialog, selected) -> {
                    if (selected == 0) {
                        skinPicker.launch(new String[]{"image/png"});
                    } else if (selected == 1) {
                        account.offlineSkinSlim = !account.offlineSkinSlim;
                        try {
                            account.save();
                            Toast.makeText(requireContext(), account.offlineSkinSlim
                                    ? R.string.offline_skin_model_alex : R.string.offline_skin_model_steve,
                                    Toast.LENGTH_SHORT).show();
                        } catch (IOException e) {
                            Log.e(TAG, "Could not save the Offline skin model.", e);
                            Toast.makeText(requireContext(), e.getMessage(), Toast.LENGTH_LONG).show();
                        }
                    } else {
                        try {
                            OfflineSkinStore.removeSkin(requireContext(), account);
                            Toast.makeText(requireContext(), R.string.offline_skin_removed, Toast.LENGTH_SHORT).show();
                        } catch (IOException e) {
                            Log.e(TAG, "Could not remove the Offline skin.", e);
                            Toast.makeText(requireContext(), e.getMessage(), Toast.LENGTH_LONG).show();
                        }
                    }
                })
                .show();
    }

    private void runInstallerWithConfirmation(boolean isCustomArgs) {
        if (ProgressKeeper.getTaskCount() == 0)
            Tools.installMod(requireActivity(), isCustomArgs);
        else
            Toast.makeText(requireContext(), R.string.tasks_ongoing, Toast.LENGTH_LONG).show();
    }
}
