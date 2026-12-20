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

  def test_play_production_edit
    steps = YAML.load_file(File.join(ROOT, ".github/workflows/release.yml")).fetch("jobs").fetch("android").fetch("steps")
    track = steps.find { |step| step["id"] == "play_track" }
    upload = steps.find { |step| step["uses"].to_s.start_with?("r0adkll/upload-google-play@") }
    assert_equal "${{ steps.play_track.outputs.edit_id }}", upload["with"]["existingEditId"]
    assert_equal track["if"], upload["if"]
    assert_equal "${{ needs.resolve-tag.outputs.version }}", track["env"]["VERSION_NAME"]
    script = track["run"]
    # Exercise the real step after OAuth, with a fake Play edit and no credentials.
    @script = <<~'BASH' + script[script.index("EDIT_JSON=")..]
      set -eo pipefail
      PKG=test.app TOKEN=test SA_JSON=unused
      curl() {
        case "${!#}" in
          */edits) echo '{"id":"42"}' ;;
          */edits/42/tracks/production) echo "$TRACK" ;;
          */edits/42/listings/en-US)
            [[ "$*" == *"PATCH"* && "$REJECT" != yes ]] || return 22
            cat > payload.json
            ;;
          */edits/42) [[ "$*" == *DELETE* ]] ;;
          *) exit 1 ;;
        esac
      }
    BASH
    assert_includes play("0.9.3"), "track=production"
    assert_includes play("0.9.2", track: "{}"), "track=internal"
    refute File.exist?(File.join(@root, "payload.json"))
    assert_includes play("0.9.2", android: "0.9.1"), "::error::"
    assert_includes play("0.9.2", reject: true), "::error::"
    assert_includes play("0.9.2"), "edit_id=42"
    assert_equal({"fullDescription" => DESCRIPTION}, JSON.parse(File.read(File.join(@root, "payload.json"))))
  end

  def play(version, android: version, track: '{"releases":[{}]}', reject: false)
    File.write(File.join(@root, "versions.properties"), "versionName=#{android}\n")
    output = File.join(@root, "output")
    File.write(output, "")
    env = {"TRACK" => track, "REJECT" => reject ? "yes" : "no", "GITHUB_OUTPUT" => output, "VERSION_NAME" => version}
    out, status = Open3.capture2e(env, "bash", "-c", @script, chdir: @root)
    assert_equal !reject && version == android, status.success?, out
    out + File.read(output)
  end
end
