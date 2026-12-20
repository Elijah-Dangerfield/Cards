require "minitest/autorun"
require "tmpdir"
require "securerandom"
require "open3"
require "yaml"
require "json"

class StoreDescriptionTest < Minitest::Test
  ROOT = File.expand_path("../..", __dir__)
  DESCRIPTION = "Play Hold'em with friends.\n\nChoose \"Start a table\"."

  def setup
    @root = Dir.mktmpdir
    locale = File.join(@root, "docs/store/0.9.2/en-US")
    FileUtils.mkdir_p(locale)
    File.write(File.join(locale, "description.txt"), DESCRIPTION + "\n")
  end

  def teardown
    FileUtils.remove_entry(@root)
  end

  def test_deliver_matches_version
    path = "apps/ios/fastlane/Fastfile"
    source = File.read(File.join(ROOT, path))
    helper = Object.new
    fastlane = File.join(@root, "apps/ios/fastlane")
    FileUtils.mkdir_p(fastlane)
    Dir.chdir(fastlane) { helper.instance_eval(source[source.index("def build_store_metadata")..], "Fastfile") }
    ["0.9.2", "0.9.3"].each do |version|
      dir = Dir.chdir(fastlane) { helper.build_store_metadata("Fixed sign-in.", version) }
      assert_equal "Fixed sign-in.", File.read(File.join(dir, "en-US/release_notes.txt"))
      description = File.join(dir, "en-US/description.txt")
      assert_equal DESCRIPTION, File.read(description) if version == "0.9.2"
      assert_equal version == "0.9.2", File.exist?(description)
    ensure
      FileUtils.remove_entry(dir) if dir
    end
  end

  def android_steps
    YAML.load_file(File.join(ROOT, ".github/workflows/release.yml")).fetch("jobs").fetch("android").fetch("steps")
  end

  def play_upload
    android_steps.find { |step| step["uses"].to_s.start_with?("r0adkll/upload-google-play@") }
  end

  def test_play_notes_filename
    FileUtils.mkdir_p(File.join(@root, "docs/release-notes"))
    File.write(File.join(@root, "docs/release-notes/0.9.2.md"), "Fixed sign-in.\n")
    FileUtils.mkdir_p(File.join(@root, ".github/scripts"))
    FileUtils.cp(File.join(ROOT, ".github/scripts/release_notes.py"), File.join(@root, ".github/scripts"))
    render = android_steps.find { |step| step["name"] == "Render release notes for Play" }.fetch("run")
    script = render.sub('${{ needs.resolve-tag.outputs.tag }}', "v0.9.2")
                   .sub('${{ needs.resolve-tag.outputs.version }}', "0.9.2")
    out, status = Open3.capture2e({"RUNNER_TEMP" => @root}, "bash", "-ec", "gh() { return 1; }\n" + script, chdir: @root)
    assert status.success?, out
    directory = play_upload.fetch("with").fetch("whatsNewDirectory")
    assert_equal "Fixed sign-in.", File.read(File.join(@root, directory, "whatsnew-en-US")).strip
  end

  def test_play_production_edit
    track = android_steps.find { |step| step["id"] == "play_track" }
    upload = play_upload
    assert_equal "${{ steps.play_track.outputs.edit_id }}", upload["with"]["existingEditId"]
    assert_includes track["if"], "!inputs.skip_play_store"
    assert_equal track["if"], upload["if"]
    assert_equal "${{ needs.resolve-tag.outputs.version }}", track["env"]["VERSION_NAME"]
    script = track["run"]
    # Exercise the real step after OAuth, with a fake Play edit and no credentials.
    @script = <<~'BASH' + script[script.index("PKG=")..]
      set -eo pipefail
      PACKAGE_NAME=test.app TOKEN=test SA_JSON=unused
      curl() {
        case "${!#}" in
          */edits) echo "$EDIT"; [[ "$FAIL" != edit ]] ;;
          */edits/42/tracks/production) echo "$TRACK"; [[ "$FAIL" != track ]] ;;
          */edits/42/listings/en-US)
            [[ "$*" == *"PATCH"* && "$FAIL" != patch ]] || return 22
            cat > payload.json
            ;;
          */edits/42) [[ "$*" == *DELETE* ]] ;;
          *) exit 1 ;;
        esac
      }
    BASH
    assert_includes play("0.9.3"), "track=production"
    assert_includes play("0.9.3", fail: "edit"), "track=internal"
    assert_includes play("0.9.2", track: '{"track":"production"}'), "track=internal"
    assert_includes play("0.9.2", track: '{"track":"production","releases":[]}'), "track=internal"
    [{fail: "edit"}, {fail: "track"}, {edit: '{"id":null}'}, {track: "invalid"},
     {track: "{}"}, {track: '{"track":"production","releases":false}'}].each do |failure|
      out = play("0.9.2", success: false, **failure)
      assert_includes out, "::error::"
      refute_includes out, "track=internal"
    end
    refute File.exist?(File.join(@root, "payload.json"))
    assert_includes play("0.9.2", android: "0.9.1", success: false), "::error::"
    assert_includes play("0.9.2", fail: "patch", success: false), "::error::"
    assert_includes play("0.9.2"), "edit_id=42"
    assert_equal({"fullDescription" => DESCRIPTION}, JSON.parse(File.read(File.join(@root, "payload.json"))))
  end

  def play(version, android: version, edit: '{"id":"42"}', fail: nil, success: true,
           track: '{"track":"production","releases":[{"status":"completed"}]}')
    File.write(File.join(@root, "versions.properties"), "versionName=#{android}\n")
    output = File.join(@root, "output")
    File.write(output, "")
    env = {"TRACK" => track, "EDIT" => edit, "FAIL" => fail, "GITHUB_OUTPUT" => output, "VERSION_NAME" => version}
    out, status = Open3.capture2e(env, "bash", "-c", @script, chdir: @root)
    assert_equal success, status.success?, out
    out + File.read(output)
  end
end
