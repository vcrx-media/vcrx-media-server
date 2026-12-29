# Written by scripts/release-formula.sh from packaging/macos/vcrx.rb.in. Do not
# edit Formula/vcrx.rb by hand.
class Vcrx < Formula
  desc "Self-hosted media server"
  homepage "https://github.com/vcrx-media/vcrx-media-server"
  url "https://github.com/vcrx-media/vcrx-media-server/releases/download/v0.5.1/vcrx-server-v0.5.1-darwin-arm64.tar.gz"
  sha256 "6490b3fad6251e30e9fa41546d8d3a06078f72e0f07f951b941804f27a45dff0"
  license "AGPL-3.0-or-later"

  depends_on arch: :arm64
  depends_on "ffmpeg"
  depends_on :macos

  def install
    libexec.install "vcrx"
    # The command and the service run with the same folders.
    (bin/"vcrx").write_env_script libexec/"vcrx",
      VCRX_CONFIG_DIR:  var/"vcrx",
      VCRX_CACHE_DIR:   var/"vcrx/cache",
      VCRX_CONFIG_FILE: etc/"vcrx.yaml",
      VCRX_FFMPEG:      formula_opt_bin("ffmpeg")/"ffmpeg",
      VCRX_FFPROBE:     formula_opt_bin("ffmpeg")/"ffprobe"

    # Homebrew keeps a changed settings file over an upgrade.
    (buildpath/"vcrx.yaml").write <<~YAML
      # VCRX settings. All options:
      # https://github.com/vcrx-media/vcrx-media-server/blob/main/deploy/vcrx.example.yaml
      media_roots: [/Users, /Volumes]
    YAML
    etc.install "vcrx.yaml"
  end

  service do
    run [opt_bin/"vcrx", "serve"]
    keep_alive true
    log_path var/"log/vcrx.log"
    error_log_path var/"log/vcrx.log"
  end

  test do
    assert_match "v#{version}", shell_output("#{bin}/vcrx version")
  end
end
