// Development builds (https://ci.moonrise.gg/job/pearlwire/). Releases are built by .github/workflows/release.yml.
pipeline {
    agent any

    options {
        skipDefaultCheckout(true)
        buildDiscarder(logRotator(numToKeepStr: '25'))
    }

    // Builds on every push the GitHub webhook reports. Jenkins registers a changed trigger on the next run.
    triggers {
        githubPush()
    }

    stages {
        stage('Checkout') {
            steps {
                checkout scm
            }
        }

        // The jar is archived before the tests so it is available early; a failed test still fails the run, which
        // keeps it out of lastSuccessfulBuild. Jenkins sets BUILD_NUMBER, which names the jar
        // (PearlWire-4.4.2-SNAPSHOT-b12.jar) and shows in the proxy's version. Jars of earlier builds in a reused
        // workspace are deleted first, so only this build's jar is archived.
        // Both stages share one Gradle daemon, which stops itself after two idle minutes.
        stage('Build') {
            steps {
                sh '''
                    set -eu
                    rm -f proxy/build/libs/PearlWire-*.jar
                    ./gradlew --console=plain -Dorg.gradle.daemon.idletimeout=120000 :velocity-proxy:shadowJar
                '''
                archiveArtifacts artifacts: 'proxy/build/libs/PearlWire-*.jar', fingerprint: true
            }
        }

        // Everything else `build` does: the tests, Checkstyle and Spotless.
        stage('Test') {
            steps {
                sh './gradlew --console=plain -Dorg.gradle.daemon.idletimeout=120000 build'
            }
        }
    }

    post {
        always {
            junit allowEmptyResults: true, testResults: '*/build/test-results/test/TEST-*.xml'
        }
    }
}
