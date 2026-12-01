// Centralized GitHub Releases configuration for Spoopify downloads.
// All three buttons automatically resolve the latest published GitHub Release assets
// via the GitHub API and fall back directly to `releases/latest/download/<asset>`.
window.SPOOPIFY_DOWNLOADS = {
  githubRepo: "garox111/Spoopify",
  version: "1.0.0",
  copyright: "Spoopify",
  linux: {
    filename: "Spoopify-Linux-x64.tar.gz",
    url: "https://github.com/garox111/Spoopify/releases/latest/download/Spoopify-Linux-x64.tar.gz",
    assetPatterns: [
      /^spoopify-linux.*\.(tar\.gz|tar\.xz|zip)$/i,
      /\.appimage$/i,
      /\.deb$/i,
      /linux.*\.(tar\.gz|tar\.xz|zip)$/i
    ]
  },
  android: {
    filename: "Spoopify.apk",
    url: "https://github.com/garox111/Spoopify/releases/latest/download/Spoopify.apk",
    assetPatterns: [
      /^spoopify.*\.apk$/i,
      /\.apk$/i
    ]
  },
  windows: {
    filename: "Spoopify-Setup.exe",
    url: "https://github.com/garox111/Spoopify/releases/latest/download/Spoopify-Setup.exe",
    assetPatterns: [
      /^spoopify-setup.*\.exe$/i,
      /setup.*\.exe$/i,
      /installer.*\.exe$/i,
      /\.msi$/i,
      /\.exe$/i
    ]
  }
};
