#compdef axl
# zsh completion for the AXL CLI.
# Load it in the current shell:  eval "$(axl completion zsh)"
# Or install it as a file named _axl in a directory from $fpath:
#   axl completion zsh > "${fpath[1]}/_axl"

_axl() {
    local cur prev
    cur="${words[CURRENT]}"
    prev="${words[CURRENT-1]}"

    if [[ "$prev" == "-m" || "$prev" == "--model" ]]; then
        local -a models
        models=(${(f)"$(axl __models 2>/dev/null)"})
        (( ${#models} )) && compadd -- $models
        return
    fi
    if [[ "$prev" == "-s" || "$prev" == "--session" ]]; then
        local -a sessions
        sessions=(${(f)"$(axl __sessions 2>/dev/null)"})
        (( ${#sessions} )) && compadd -- $sessions
        return
    fi
    if [[ "$prev" == "completion" ]]; then
        compadd bash zsh
        return
    fi
    if [[ "$prev" == "-k" || "$prev" == "--key" || "$prev" == "--base-url" || "$prev" == "--max-tasks" || "$prev" == "--steps" || "$prev" == "auth" ]]; then
        return
    fi
    if [[ "$cur" == -* ]]; then
        compadd -- -h --help -v --version -m --model -k --key -s --session --base-url --max-tasks --steps
        return
    fi
    # Complete the command when no command word has been typed yet.
    # Options with a value take the next word as their value.
    local -i i=2
    while (( i < CURRENT )); do
        case "${words[i]}" in
            -m|--model|-k|--key|-s|--session|--base-url|--max-tasks|--steps) (( i += 2 )) ;;
            -*) (( i += 1 )) ;;
            *) break ;;
        esac
    done
    if (( CURRENT <= i )); then
        local -a commands
        commands=(
            'chat:Start an interactive chat'
            'run:Send one prompt and print the reply'
            'models:List model IDs from NVIDIA'
            'test:Check the key and the selected model'
            'auth:Save the NVIDIA API key on this machine'
            'harness:Run one agent with tools (files and shell commands)'
            'agent:Same as harness'
            'boss:Boss plans tasks and runs one agent for each task'
            'completion:Print the shell completion script (bash or zsh)'
            'help:Show this help'
            'version:Show the version'
        )
        _describe -t commands 'axl command' commands
        return
    fi
}

if [ "$funcstack[1]" = "_axl" ]; then
    _axl "$@"
else
    compdef _axl axl
fi
