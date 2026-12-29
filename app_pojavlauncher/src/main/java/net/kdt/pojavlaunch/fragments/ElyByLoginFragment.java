package net.kdt.pojavlaunch.fragments;

import android.os.Bundle;
import android.view.View;
import android.widget.EditText;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;

import net.kdt.pojavlaunch.R;
import net.kdt.pojavlaunch.Tools;
import net.kdt.pojavlaunch.extra.ExtraConstants;
import net.kdt.pojavlaunch.extra.ExtraCore;

public class ElyByLoginFragment extends Fragment {
    public static final String TAG = "ELYBY_LOGIN_FRAGMENT";

    public ElyByLoginFragment() {
        super(R.layout.fragment_elyby_login);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        EditText username = view.findViewById(R.id.elyby_username);
        EditText password = view.findViewById(R.id.elyby_password);
        EditText totp = view.findViewById(R.id.elyby_totp);
        view.findViewById(R.id.elyby_login_button).setOnClickListener(v -> {
            String login = username.getText().toString().trim();
            String secret = password.getText().toString();
            String code = totp.getText().toString().trim();
            if (login.isEmpty() || login.length() > 320 || secret.isEmpty() || secret.length() > 1024
                    || (!code.isEmpty() && !code.matches("[0-9]{6,8}"))) {
                Toast.makeText(requireContext(), R.string.elyby_invalid_input, Toast.LENGTH_LONG).show();
                return;
            }

            ExtraCore.setValue(ExtraConstants.ELYBY_LOGIN_TODO, new String[]{login, secret, code});
            password.setText("");
            totp.setText("");
            Tools.backToMainMenu(requireActivity());
        });
    }
}
